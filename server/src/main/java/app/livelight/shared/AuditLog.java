package app.livelight.shared;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Sensitive actions, kept after the room or account is gone. Call inside the
 * transaction that makes the change. Never pass a token, key, code or password.
 */
@Repository
public class AuditLog {

    public record Entry(long id, long at, String actor, UUID actorId, String action, String roomCode, String detail) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    AuditLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(UUID actorId, String actor, String action, String roomCode, String detail) {
        jdbc.sql("INSERT INTO audit_log (at, actor_id, actor, action, room_code, detail) VALUES (?, ?, ?, ?, ?, ?)")
                .param(time(clock.instant())).param(actorId).param(actor).param(action).param(roomCode).param(detail).update();
    }

    /** Newest first. `before` is the last id already shown, or null for the first page. */
    public List<Entry> page(Long before, int limit) {
        return jdbc.sql("SELECT * FROM audit_log WHERE id < ? ORDER BY id DESC LIMIT ?")
                .param(before == null ? Long.MAX_VALUE : before).param(limit)
                .query((rs, i) -> new Entry(rs.getLong("id"), instant(rs, "at").toEpochMilli(), rs.getString("actor"),
                        rs.getObject("actor_id", UUID.class), rs.getString("action"), rs.getString("room_code"), rs.getString("detail")))
                .list();
    }
}
