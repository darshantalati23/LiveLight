package app.livelight.room;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.time.Instant;
import java.util.List;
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

    /** `phase` uses the frontend's names. `participantId` and `result` are set when the event is about someone. */
    public record Data(String text, String by, int question, int attempt, String phase, boolean practice,
                       UUID participantId, String result, UUID stageId) {
    }

    public record Event(UUID id, long seq, Kind kind, UUID commandId, Data data, Instant at) {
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
        UUID roomId = change.room().id();
        long seq = jdbc.sql("UPDATE rooms SET version = version + 1, expires_at = ? WHERE id = ? RETURNING version")
                .param(time(change.now().plus(RoomStore.RETENTION))).param(roomId).query(Long.class).single();
        Data data = jdbc.sql("""
                SELECT r.status, r.question_number, a.status AS attempt_status, a.number, d.practice,
                       COALESCE(d.stage_id, (SELECT id FROM stages WHERE room_id = r.id
                       ORDER BY (status <> 'UPCOMING') DESC, CASE WHEN status = 'UPCOMING' THEN ordinal ELSE -ordinal END LIMIT 1)) AS stage_id
                FROM rooms r LEFT JOIN attempts a ON a.id = r.current_attempt_id LEFT JOIN rounds d ON d.id = a.round_id
                WHERE r.id = ?""").param(roomId)
                .query((rs, i) -> new Data(text, change.by(), rs.getInt("question_number"), Math.max(1, rs.getInt("number")),
                        phase(Room.Status.valueOf(rs.getString("status")), rs.getString("attempt_status")),
                        rs.getBoolean("practice"), participantId, result, rs.getObject("stage_id", UUID.class)))
                .single();
        jdbc.sql("INSERT INTO room_events (room_id, seq, id, kind, command_id, data, created_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)")
                .param(roomId).param(seq).param(UUID.randomUUID()).param(kind.name()).param(change.commandId())
                .param(json.writeValueAsString(data)).param(time(change.now())).update();
        return seq;
    }

    public List<Event> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? ORDER BY seq").param(roomId)
                .query((rs, i) -> new Event(rs.getObject("id", UUID.class), rs.getLong("seq"), Kind.valueOf(rs.getString("kind")),
                        rs.getObject("command_id", UUID.class), json.readValue(rs.getString("data"), Data.class),
                        instant(rs, "created_at")))
                .list();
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
