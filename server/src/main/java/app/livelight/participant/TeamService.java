package app.livelight.participant;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.Stage;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** Team changes share the room lock with arbitration. */
@Service
public class TeamService {
    private final JdbcClient jdbc;
    private final ParticipantService participants;
    private final RoomEvents events;

    TeamService(JdbcClient jdbc, ParticipantService participants, RoomEvents events) {
        this.jdbc = jdbc;
        this.participants = participants;
        this.events = events;
    }

    public record Team(UUID id, String name, UUID captainId, UUID selectedId) {}

    public List<Team> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM teams WHERE room_id = ? ORDER BY name_key, id").param(roomId)
                .query((rs, row) -> new Team(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("captain_id", UUID.class), rs.getObject("selected_id", UUID.class))).list();
    }

    public void save(Change change, UUID id, DisplayName name) {
        Room room = change.room();
        requireLobby(room);
        List<Team> teams = all(room.id());
        if (id != null) require(teams, id);
        if (id == null && teams.size() >= room.capacity()) throw new Rejection(RejectionCode.ROOM_FULL);
        if (jdbc.sql("SELECT id FROM teams WHERE room_id = ? AND name_key = ?").param(room.id()).param(name.key())
                .query(UUID.class).optional().filter(other -> !other.equals(id)).isPresent())
            throw new Rejection(RejectionCode.NAME_TAKEN);
        if (id == null) {
            UUID team = UUID.randomUUID();
            jdbc.sql("INSERT INTO teams (id, room_id, name, name_key) VALUES (?, ?, ?, ?)")
                    .param(team).param(room.id()).param(name.text()).param(name.key()).update();
            jdbc.sql("INSERT INTO contestants (id, room_id, team_id) VALUES (?, ?, ?)")
                    .param(team).param(room.id()).param(team).update();
        } else {
            jdbc.sql("UPDATE teams SET name = ?, name_key = ? WHERE id = ?")
                    .param(name.text()).param(name.key()).param(id).update();
        }
        events.append(change, RoomEvents.Kind.PEOPLE, "Team saved: " + name.text());
    }

    public void remove(Change change, UUID id) {
        Room room = change.room();
        requireLobby(room);
        require(all(room.id()), id);
        if (participants.all(room.id()).stream().anyMatch(p -> id.equals(p.teamId()))
                || jdbc.sql("SELECT EXISTS (SELECT 1 FROM buzzes WHERE contestant_id = ?) OR "
                + "EXISTS (SELECT 1 FROM score_entries WHERE contestant_id = ?)")
                .param(id).param(id).query(Boolean.class).single())
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Only unused teams can be removed");
        jdbc.sql("DELETE FROM teams WHERE id = ?").param(id).update();
        events.append(change, RoomEvents.Kind.PEOPLE, "Unused team removed");
    }

    public void assign(Change change, UUID playerId, UUID teamId, boolean self) {
        Room room = change.room();
        requireLobby(room);
        if (self && !room.selfSelectTeams()) throw new Rejection(RejectionCode.UNAUTHORIZED);
        Participant player = participants.require(room.id(), playerId);
        if (player.status() == Participant.Status.REMOVED) throw new Rejection(RejectionCode.NOT_ELIGIBLE);
        if (teamId != null) require(all(room.id()), teamId);
        if (Objects.equals(teamId, player.teamId())) throw new Rejection(RejectionCode.ALREADY_DONE);
        if (player.teamId() != null) {
            jdbc.sql("""
                    UPDATE teams SET captain_id = NULLIF(captain_id, ?), selected_id = NULLIF(selected_id, ?) WHERE id = ?
                    """).param(playerId).param(playerId).param(player.teamId()).update();
        }
        jdbc.sql("UPDATE participants SET team_id = ? WHERE id = ?").param(teamId).param(playerId).update();
        // The history keeps which team, not only that the team changed, so a replay of any
        // earlier moment can rebuild who was on which team then (IND-02).
        events.appendTeamChange(change, player.name() + " changed teams", playerId, teamId);
    }

    public void assignAll(Change change, List<UUID> playerIds, UUID teamId) {
        boolean changed = false;
        for (UUID id : playerIds.stream().distinct().toList()) {
            try {
                assign(change, id, teamId, false);
                changed = true;
            } catch (Rejection e) {
                if (e.code != RejectionCode.ALREADY_DONE) throw e;
            }
        }
        if (!changed) throw new Rejection(RejectionCode.ALREADY_DONE);
    }

    public void designate(Change change, UUID teamId, UUID playerId, boolean captain) {
        Room room = change.room();
        requireTeams(room);
        if (room.currentAttemptId() != null)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Clear the current question before changing team roles");
        require(all(room.id()), teamId);
        if (playerId != null) {
            Participant player = participants.require(room.id(), playerId);
            if (!teamId.equals(player.teamId()) || !player.competing())
                throw new Rejection(RejectionCode.NOT_ELIGIBLE, "Select an approved member of this team");
        }
        jdbc.sql(captain ? "UPDATE teams SET captain_id = ? WHERE id = ?" : "UPDATE teams SET selected_id = ? WHERE id = ?")
                .param(playerId).param(teamId).update();
        events.append(change, RoomEvents.Kind.PEOPLE, captain ? "Team captain updated" : "Selected player updated");
    }

    public static UUID contestant(Room room, Participant player) {
        return room.teamPlay() ? player.teamId() : player.id();
    }

    /** Shared by command validation and the private participant projection. */
    public static String blocked(Room room, Stage stage, Participant player, List<Team> teams, Set<UUID> qualifiers,
                                 Set<UUID> excluded) {
        if (!player.active()) return "You are not approved to buzz";
        UUID contestant = contestant(room, player);
        if (contestant == null) return "You have not yet been assigned to a team";
        String who = room.teamPlay() ? "Your team" : "You";
        if (stage.ordinal() > 1 && !qualifiers.contains(contestant)) return who + " did not qualify for this stage";
        if (excluded.contains(contestant)) return who + " already attempted this question";
        if (room.teamPlay()) {
            Team team = require(teams, contestant);
            if (stage.teamPolicy().equals("captain") && !player.id().equals(team.captainId()))
                return "Only your team captain can buzz";
            if (stage.teamPolicy().equals("selected") && !player.id().equals(team.selectedId()))
                return "You have not been selected for this question";
        }
        return null;
    }

    public static Team require(List<Team> teams, UUID id) {
        return teams.stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "That team is not in this room"));
    }

    private static void requireLobby(Room room) {
        requireTeams(room);
        if (room.status() != Room.Status.LOBBY || room.currentAttemptId() != null)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Team membership is locked during play");
    }

    private static void requireTeams(Room room) {
        if (!room.teamPlay()) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "This event is for individuals");
    }
}
