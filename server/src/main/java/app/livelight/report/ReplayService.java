package app.livelight.report;

import static app.livelight.shared.Sql.time;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    record Moment(Line line, String stage, List<Standings.Row> standings, List<Standings.Row> stageStandings, List<Press> presses) {
    }

    private final JdbcClient jdbc;
    private final RoomEvents events;
    private final SnapshotLoader loader;

    ReplayService(JdbcClient jdbc, RoomEvents events, SnapshotLoader loader) {
        this.jdbc = jdbc;
        this.events = events;
        this.loader = loader;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 10)
    public Timeline timeline(UUID roomId, int from) {
        int total = jdbc.sql("SELECT count(*) FROM room_events WHERE room_id = ? AND kind <> 'QUIET'").param(roomId).query(Integer.class).single();
        boolean complete = jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM room_events WHERE room_id = ? AND data->>'action' IS NULL)")
                .param(roomId).query(Boolean.class).single();
        return new Timeline(events.page(roomId, from, PAGE_SIZE).stream().map(ReplayService::line).toList(), from, total, PAGE_SIZE, complete);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 10)
    public Moment moment(UUID roomId, long seq) {
        RoomEvents.Event event = events.find(roomId, seq).orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "There is no such moment"));
        Views.Snapshot now = loader.load(roomId);
        Views.Snapshot then = now.at(peopleAt(now, event), now.scores().stream().filter(e -> e.seq() <= seq).toList());
        Stage stage = now.stages().stream().filter(s -> s.id().equals(event.data().stageId())).findFirst().orElse(null);
        return new Moment(line(event), stage == null ? null : stage.name(), Views.standings(then, null),
                stage == null ? List.of() : Views.standings(then, stage), presses(now, event));
    }

    /** Who was in the room then. Someone whose joining predates the structured history counts with their present status. */
    private List<Participant> peopleAt(Views.Snapshot now, RoomEvents.Event event) {
        Map<UUID, Participant.Status> status = new HashMap<>();
        for (RoomEvents.Event change : events.rosterChanges(event.roomId(), event.seq())) {
            RoomEvents.Data d = change.data();
            Participant.Status to = Participant.Status.valueOf(d.result().toUpperCase());
            if (d.participantId() != null) status.put(d.participantId(), to);
            if (d.people() != null) d.people().forEach(id -> status.put(id, to));
        }
        Set<UUID> recorded = now.events().stream().filter(e -> "join".equals(e.data().action())).map(e -> e.data().participantId())
                .filter(Objects::nonNull).collect(Collectors.toSet());
        return now.participants().stream()
                .filter(p -> recorded.contains(p.id()) ? status.containsKey(p.id()) : p.joinedAt() <= event.at().toEpochMilli())
                .map(p -> new Participant(p.id(), p.name(), status.getOrDefault(p.id(), p.status()), false, p.joinedAt(), p.teamId())).toList();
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
