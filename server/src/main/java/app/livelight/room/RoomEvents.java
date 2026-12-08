package app.livelight.room;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/**
 * The room's append-only history. Appending is also what raises the room
 * version, so a change and its event always share one number and one transaction.
 */
@Repository
public class RoomEvents {

    public enum Kind {
        EVENT, ROUND, BUZZ, JUDGE, SCORE, PEOPLE,
        /** Raises the version but is not worth a line in the host's log. */
        QUIET
    }

    /**
     * `phase` uses the frontend's names. `participantId` and `result` are set when the event is about someone.
     * Reports and replay read these fields and never `text`. Events from before version 3 of the
     * schema have no `action`, `actorId`, `attemptId` or `people`.
     *
     * @param people whose status changed to `result`
     */
    public record Data(String text, String by, int question, int attempt, String phase, boolean practice,
                       UUID participantId, String result, UUID stageId, String action, UUID actorId, UUID attemptId, List<UUID> people) {
    }

    public record Event(UUID id, UUID roomId, long seq, Kind kind, UUID commandId, Data data, Instant at) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    RoomEvents(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public long append(Change change, Kind kind, String text) {
        return append(change, kind, text, null, null);
    }

    /** Call after the change itself, so the event records the state it led to. Returns the new room version. */
    public long append(Change change, Kind kind, String text, UUID participantId, String result) {
        return append(change, kind, text, participantId, result, null);
    }

    public long append(Change change, Kind kind, String text, UUID participantId, String result, List<UUID> people) {
        UUID roomId = change.room().id();
        long seq = jdbc.sql("""
                UPDATE rooms SET version = version + 1, active_at = ?, expires_at = ?::timestamptz + retention_days * interval '1 day'
                WHERE id = ? RETURNING version""")
                .param(time(change.now())).param(time(change.now())).param(roomId).query(Long.class).single();
        Data data = jdbc.sql("""
                SELECT r.status, r.question_number, r.current_attempt_id, a.status AS attempt_status, a.number, d.practice,
                       COALESCE(d.stage_id, (SELECT id FROM stages WHERE room_id = r.id
                       ORDER BY (status <> 'UPCOMING') DESC, CASE WHEN status = 'UPCOMING' THEN ordinal ELSE -ordinal END LIMIT 1)) AS stage_id
                FROM rooms r LEFT JOIN attempts a ON a.id = r.current_attempt_id LEFT JOIN rounds d ON d.id = a.round_id
                WHERE r.id = ?""").param(roomId)
                .query((rs, i) -> new Data(text, change.by(), rs.getInt("question_number"), Math.max(1, rs.getInt("number")),
                        phase(Room.Status.valueOf(rs.getString("status")), rs.getString("attempt_status")),
                        rs.getBoolean("practice"), participantId, result, rs.getObject("stage_id", UUID.class),
                        change.action(), change.hostAuditId(), rs.getObject("current_attempt_id", UUID.class), people))
                .single();
        jdbc.sql("INSERT INTO room_events (room_id, seq, id, kind, command_id, data, created_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)")
                .param(roomId).param(seq).param(UUID.randomUUID()).param(kind.name()).param(change.commandId())
                .param(json.writeValueAsString(data)).param(time(change.now())).update();
        return seq;
    }

    public List<Event> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? ORDER BY seq").param(roomId)
                .query(this::map).list();
    }

    /** Lines of the history, oldest first, without the quiet ones. */
    public List<Event> page(UUID roomId, int offset, int limit) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND kind <> 'QUIET' ORDER BY seq LIMIT ? OFFSET ?")
                .param(roomId).param(limit).param(offset).query(this::map).list();
    }

    /** Every change to who was in the room, up to and including one event. */
    public List<Event> rosterChanges(UUID roomId, long upTo) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND seq <= ? AND data->>'action' IN ('join', 'participant.status') ORDER BY seq")
                .param(roomId).param(upTo).query(this::map).list();
    }

    public Optional<Event> find(UUID roomId, long seq) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND seq = ?").param(roomId).param(seq).query(this::map).optional();
    }

    private Event map(ResultSet rs, int row) throws SQLException {
        return new Event(rs.getObject("id", UUID.class), rs.getObject("room_id", UUID.class), rs.getLong("seq"), Kind.valueOf(rs.getString("kind")),
                rs.getObject("command_id", UUID.class), json.readValue(rs.getString("data"), Data.class), instant(rs, "created_at"));
    }

    /** Joins the room and attempt states into the single phase the screens use. */
    public static String phase(Room.Status room, String attemptStatus) {
        if (room == Room.Status.FINISHED) return "finished";
        if (attemptStatus == null) return room == Room.Status.LOBBY ? "lobby" : "ready";
        return switch (attemptStatus) {
            case "ARMED" -> "armed";
            case "CAPTURING" -> "capturing";
            case "BUZZED" -> "answering";
            default -> "resolved";
        };
    }
}
