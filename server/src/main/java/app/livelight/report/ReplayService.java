package app.livelight.report;

import static app.livelight.shared.Sql.time;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.live.SnapshotLoader;
import app.livelight.live.Views;
import app.livelight.participant.Participant;
import app.livelight.room.RoomEvents;
import app.livelight.room.Stage;
import app.livelight.room.StageService;
import app.livelight.scoring.ScoreService;
import app.livelight.scoring.Standings;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/**
 * Looks back at an event. Only ever reads. A past moment is the score ledger and the
 * roster changes added up to that point; see docs/adr/0016.
 */
@Service
class ReplayService {

    static final int PAGE_SIZE = 100;

    record Line(long seq, long at, String kind, RoomEvents.Data data) {
    }

    /** `complete` is false if some events predate the structured history. */
    record Timeline(List<Line> lines, int from, int total, int pageSize, boolean complete) {
    }

    record Press(int position, String name, String contestant, long offsetMs, String result) {
    }

    /**
     * @param partial true when part of this moment could not be rebuilt from the history and today's
     *                value stands in for it: team membership changed before schema version 5, which
     *                recorded that someone changed teams but not which team. Never guessed.
     */
    record Moment(Line line, String stage, List<Standings.Row> standings, List<Standings.Row> stageStandings, List<Press> presses,
                  boolean partial) {
    }

    private final JdbcClient jdbc;
    private final RoomEvents events;
    private final SnapshotLoader loader;
    private final ScoreService scores;

    ReplayService(JdbcClient jdbc, RoomEvents events, SnapshotLoader loader, ScoreService scores) {
        this.jdbc = jdbc;
        this.events = events;
        this.loader = loader;
        this.scores = scores;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 10)
    public Timeline timeline(UUID roomId, int from) {
        int total = jdbc.sql("SELECT count(*) FROM room_events WHERE room_id = ? AND kind <> 'QUIET'").param(roomId).query(Integer.class).single();
        return new Timeline(events.page(roomId, from, PAGE_SIZE).stream().map(ReplayService::line).toList(), from, total, PAGE_SIZE,
                events.structured(roomId));
    }

    /**
     * The room as it stood just after event `seq`: who was there and on which team (from the
     * roster and team changes up to then), the totals of the ledger up to then, and the rosters
     * of stages already completed by then. Names are today's, as everywhere else.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 10)
    public Moment moment(UUID roomId, long seq) {
        RoomEvents.Event event = events.find(roomId, seq).orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "There is no such moment"));
        Views.Snapshot now = loader.load(roomId, SnapshotLoader.Needs.SHARED);
        Teams teams = teamsAt(roomId, seq);
        Views.Snapshot then = now.at(seq, peopleAt(now, event, teams), scores.totals(roomId, seq));
        Stage stage = now.stages().stream().filter(s -> s.id().equals(event.data().stageId())).findFirst().orElse(null);
        // A stage completed after this moment was still being played at it.
        StageService.Roster roster = stage == null ? null : now.rosters().get(stage.id());
        Stage stageThen = roster != null && roster.fromSeq() > seq ? stage.withStatus(Stage.Status.ACTIVE) : stage;
        return new Moment(line(event), stage == null ? null : stage.name(), Views.standings(then, null),
                stage == null ? List.of() : Views.standings(then, stageThen), presses(now, event), teams.partial());
    }

    /**
     * @param team    participant → team at that moment, for everyone whose every assignment up to then is recorded
     * @param unknown participants with an assignment from before schema version 5, whose team is not known
     */
    private record Teams(Map<UUID, UUID> team, Set<UUID> unknown) {
        boolean partial() {
            return !unknown.isEmpty();
        }
    }

    /**
     * Team membership as of event `seq`, from the team changes in the history. Players join with
     * no team, so someone with no change up to then had none. Later reassignments are not seen.
     */
    private Teams teamsAt(UUID roomId, long seq) {
        Map<UUID, UUID> team = new HashMap<>();
        Set<UUID> unknown = new HashSet<>();
        jdbc.sql("""
                SELECT (data->>'participantId')::uuid AS participant, (data->>'teamId')::uuid AS team,
                       -- A JSON null (no team) is present; a missing key means an event from before schema version 5.
                       (data->'teamId') IS NOT NULL AS recorded
                FROM room_events WHERE room_id = ? AND seq <= ? AND data->>'action' IN ('team.assign', 'team.select') ORDER BY seq""")
                .param(roomId).param(seq).query((rs, i) -> {
                    UUID participant = rs.getObject("participant", UUID.class);
                    if (participant == null) return null;
                    if (rs.getBoolean("recorded")) {
                        team.put(participant, rs.getObject("team", UUID.class));
                        unknown.remove(participant);
                    } else {
                        unknown.add(participant);
                    }
                    return null;
                }).list();
        return new Teams(team, unknown);
    }

    /** Who was in the room then. Someone whose joining predates the structured history counts with their present status. */
    private List<Participant> peopleAt(Views.Snapshot now, RoomEvents.Event event, Teams teams) {
        Map<UUID, Participant.Status> status = new HashMap<>();
        for (RoomEvents.Event change : events.rosterChanges(event.roomId(), event.seq())) {
            RoomEvents.Data d = change.data();
            Participant.Status to = Participant.Status.valueOf(d.result().toUpperCase());
            if (d.participantId() != null) status.put(d.participantId(), to);
            if (d.people() != null) d.people().forEach(id -> status.put(id, to));
        }
        Set<UUID> recorded = events.joinsRecorded(event.roomId());
        return now.participants().stream()
                .filter(p -> recorded.contains(p.id()) ? status.containsKey(p.id()) : p.joinedAt() <= event.at().toEpochMilli())
                .map(p -> new Participant(p.id(), p.name(), status.getOrDefault(p.id(), p.status()), false, p.joinedAt(),
                        teams.unknown().contains(p.id()) ? p.teamId() : teams.team().get(p.id())))
                .toList();
    }

    /** The buzzes of the question on screen at that moment, with only the judgements made by then. */
    private List<Press> presses(Views.Snapshot now, RoomEvents.Event event) {
        if (event.data().attemptId() == null) return List.of();
        Map<UUID, String> teams = now.teams().stream().collect(Collectors.toMap(t -> t.id(), t -> t.name()));
        return jdbc.sql("""
                SELECT b.position, b.offset_ms, b.contestant_id, p.name, CASE WHEN b.judged_at <= ? THEN lower(b.result) END AS result
                FROM buzzes b JOIN participants p ON p.id = b.participant_id
                WHERE b.attempt_id = ? AND b.accepted_at <= ? ORDER BY b.position LIMIT 500""")
                .param(time(event.at())).param(event.data().attemptId()).param(time(event.at()))
                .query((rs, i) -> new Press(rs.getInt("position"), rs.getString("name"),
                        teams.getOrDefault(rs.getObject("contestant_id", UUID.class), rs.getString("name")), rs.getLong("offset_ms"), rs.getString("result")))
                .list();
    }

    private static Line line(RoomEvents.Event e) {
        return new Line(e.seq(), e.at().toEpochMilli(), e.kind().name().toLowerCase(), e.data());
    }
}
