package app.livelight.room;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Locale;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

@Repository
public class RoomStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    RoomStore(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Optional<Room> findByCode(String code) {
        return jdbc.sql("SELECT * FROM rooms WHERE code = ? AND expires_at > ?")
                .param(normaliseCode(code)).param(time(clock.instant())).query(RoomStore::map).optional();
    }

    public Room requireByCode(String code) {
        return findByCode(code).orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND));
    }

    /** The room as the current transaction sees it. */
    public Room get(UUID id) {
        return jdbc.sql("SELECT * FROM rooms WHERE id = ?").param(id).query(RoomStore::map).optional()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND));
    }

    /**
     * Every change to a room starts here. The row lock is held until the
     * transaction ends, so changes to one room happen strictly one at a time,
     * across threads and across server processes.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Room lock(UUID id) {
        return jdbc.sql("SELECT * FROM rooms WHERE id = ? FOR UPDATE").param(id).query(RoomStore::map).optional()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND));
    }

    /** Like lock(), but gives up at once if someone else holds the room. For background work that can try again. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Room> lockIfFree(UUID id) {
        return jdbc.sql("SELECT * FROM rooms WHERE id = ? FOR UPDATE SKIP LOCKED").param(id).query(RoomStore::map).optional();
    }

    public Stage stage(UUID roomId) {
        List<Stage> stages = stages(roomId);
        return stages.stream().filter(s -> s.status() != Stage.Status.UPCOMING).reduce((a, b) -> b).orElse(stages.getFirst());
    }

    public List<Stage> stages(UUID roomId) {
        return jdbc.sql("SELECT * FROM stages WHERE room_id = ? ORDER BY ordinal").param(roomId)
                .query((rs, i) -> new Stage(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("questions"),
                        rs.getInt("points_correct"), rs.getInt("points_incorrect"), rs.getInt("points_partial"),
                        rs.getInt("ordinal"), Stage.Status.valueOf(rs.getString("status")), rs.getString("mode"),
                        rs.getString("team_policy"), rs.getInt("capture_ms"), rs.getInt("qualify_count"))).list();
    }

    public void saveTimer(UUID roomId, Timer timer) {
        Timer t = timer == null ? new Timer(null, 0, 0, null, false) : timer;
        jdbc.sql("""
                UPDATE rooms SET timer_kind = ?, timer_total_ms = ?, timer_remaining_ms = ?, timer_ends_at = ?,
                                 timer_held_by_pause = ? WHERE id = ?""")
                .param(t.kind()).param(t.totalMs()).param(t.remainingMs()).param(time(t.endsAt()))
                .param(t.heldByPause()).param(roomId).update();
    }

    public static String normaliseCode(String code) {
        return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static Room map(ResultSet rs, int row) throws SQLException {
        String timerKind = rs.getString("timer_kind");
        Timer timer = timerKind == null ? null : new Timer(timerKind, rs.getLong("timer_total_ms"),
                rs.getLong("timer_remaining_ms"), instant(rs, "timer_ends_at"), rs.getBoolean("timer_held_by_pause"));
        return new Room(
                rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                Room.Status.valueOf(rs.getString("status")), rs.getBoolean("paused"), rs.getBoolean("suspended"),
                rs.getBoolean("locked"), rs.getLong("version"), rs.getInt("question_number"),
                rs.getObject("current_attempt_id", UUID.class),
                rs.getInt("capacity"), rs.getBoolean("late_join"), rs.getBoolean("require_approval"),
                rs.getString("passcode_hash"), rs.getString("leaderboard"), rs.getBoolean("spectators"),
                rs.getInt("question_seconds"), rs.getInt("answer_seconds"), rs.getString("recovery_key_hash"),
                rs.getString("scene"), rs.getString("announcement"), rs.getBoolean("hide_scores"), timer,
                instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "finished_at"),
                rs.getString("participation"), rs.getBoolean("self_select_teams"), rs.getObject("owner_id", UUID.class));
    }
}
