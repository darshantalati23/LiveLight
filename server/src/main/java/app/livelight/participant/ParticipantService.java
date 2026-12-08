package app.livelight.participant;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.participant.Participant.Status;
import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomEvents.Kind;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** Who is in the room. Every method that changes something expects the room to be locked. */
@Service
public class ParticipantService {

    private final JdbcClient jdbc;
    private final RoomEvents events;

    ParticipantService(JdbcClient jdbc, RoomEvents events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    public List<Participant> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM participants WHERE room_id = ? ORDER BY joined_at, id").param(roomId)
                .query((rs, i) -> new Participant(rs.getObject("id", UUID.class), rs.getString("name"),
                        Status.valueOf(rs.getString("status")), rs.getBoolean("ready"), instant(rs, "joined_at").toEpochMilli(),
                        rs.getObject("team_id", UUID.class)))
                .list();
    }

    /** Looking up by room as well keeps one room's ids useless in another. */
    public Participant require(UUID roomId, UUID id) {
        return all(roomId).stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "That player is not in this room"));
    }

    /** The passcode has already been checked. Capacity cannot be overshot, because the room is locked. */
    public UUID join(Change change, DisplayName name) {
        Room room = change.room();
        if (room.suspended()) throw new Rejection(RejectionCode.SUSPENDED);
        if (room.finished()) throw new Rejection(RejectionCode.FINISHED);
        if (!room.entriesOpen()) throw new Rejection(RejectionCode.REGISTRATION_CLOSED);
        long seats = all(room.id()).stream().filter(p -> p.status() != Status.REMOVED).count();
        if (seats >= room.capacity()) throw new Rejection(RejectionCode.ROOM_FULL);
        requireFreeName(room.id(), name, null);
        UUID id = UUID.randomUUID();
        Status status = room.requireApproval() ? Status.PENDING : Status.ACTIVE;
        jdbc.sql("INSERT INTO participants (id, room_id, name, name_key, status, joined_at) VALUES (?, ?, ?, ?, ?, ?)")
                .param(id).param(room.id()).param(name.text()).param(name.key()).param(status.name())
                .param(time(change.now())).update();
        if (!room.teamPlay()) {
            jdbc.sql("INSERT INTO contestants (id, room_id, participant_id) VALUES (?, ?, ?)")
                    .param(id).param(room.id()).param(id).update();
        }
        events.append(change, Kind.PEOPLE, name.text() + (status == Status.PENDING ? " asked to join" : " joined"), id,
                status.name().toLowerCase());
        return id;
    }

    public void setReady(Change change, UUID participantId, boolean ready) {
        if (!require(change.room().id(), participantId).active()) throw new Rejection(RejectionCode.NOT_ELIGIBLE);
        jdbc.sql("UPDATE participants SET ready = ? WHERE id = ?").param(ready).param(participantId).update();
        events.append(change, Kind.QUIET, "");
    }

    /** Approve, suspend, restore or remove. Removal is final. */
    public void setStatus(Change change, List<UUID> ids, Status status) {
        List<Participant> everyone = all(change.room().id());
        List<String> names = new ArrayList<>();
        List<UUID> changed = new ArrayList<>();
        for (Participant p : everyone) {
            if (!ids.contains(p.id()) || p.status() == status || p.status() == Status.REMOVED) continue;
            jdbc.sql("UPDATE participants SET status = ?, ready = false WHERE id = ?").param(status.name()).param(p.id()).update();
            names.add(p.name());
            changed.add(p.id());
        }
        if (names.isEmpty()) throw new Rejection(RejectionCode.ALREADY_DONE);
        String verb = switch (status) {
            case ACTIVE -> "let in";
            case SUSPENDED -> "suspended";
            default -> "removed";
        };
        events.append(change, Kind.PEOPLE, (names.size() > 3 ? names.size() + " people" : String.join(", ", names)) + " " + verb,
                null, status.name().toLowerCase(), changed);
    }

    public void rename(Change change, UUID id, DisplayName name) {
        Participant p = require(change.room().id(), id);
        if (p.status() == Status.REMOVED) throw new Rejection(RejectionCode.NOT_FOUND);
        requireFreeName(change.room().id(), name, id);
        jdbc.sql("UPDATE participants SET name = ?, name_key = ? WHERE id = ?")
                .param(name.text()).param(name.key()).param(id).update();
        events.append(change, Kind.PEOPLE, p.name() + " renamed to " + name.text());
    }

    private void requireFreeName(UUID roomId, DisplayName name, UUID except) {
        boolean taken = jdbc.sql("SELECT id FROM participants WHERE room_id = ? AND name_key = ? AND status <> 'REMOVED'")
                .param(roomId).param(name.key()).query(UUID.class).list().stream().anyMatch(id -> !id.equals(except));
        if (taken) throw new Rejection(RejectionCode.NAME_TAKEN);
    }
}
