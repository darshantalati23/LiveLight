package app.livelight.room;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
     * @param teamId for a team assignment, the team `participantId` joined; null for "no team". Events from before
     *               version 5 of the schema have no `teamId` key at all, which ReplayService tells apart from null
     */
    public record Data(String text, String by, int question, int attempt, String phase, boolean practice,
                       UUID participantId, String result, UUID stageId, String action, UUID actorId, UUID attemptId, List<UUID> people,
                       UUID teamId) {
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
        return append(change, kind, text, participantId, result, people, null);
    }

    /** For a team assignment: records which team, so a replay can rebuild membership as it was (IND-02). */
    public long appendTeamChange(Change change, String text, UUID participantId, UUID teamId) {
        return append(change, Kind.PEOPLE, text, participantId, null, null, teamId);
    }

    private long append(Change change, Kind kind, String text, UUID participantId, String result, List<UUID> people, UUID teamId) {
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
                        change.action(), change.hostAuditId(), rs.getObject("current_attempt_id", UUID.class), people, teamId))
                .single();
        jdbc.sql("INSERT INTO room_events (room_id, seq, id, kind, command_id, data, created_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)")
                .param(roomId).param(seq).param(UUID.randomUUID()).param(kind.name()).param(change.commandId())
                .param(json.writeValueAsString(data)).param(time(change.now())).update();
        return seq;
    }

    /** Lines of the history, oldest first, without the quiet ones. Stable: events are only ever appended. */
    public List<Event> page(UUID roomId, int offset, int limit) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND kind <> 'QUIET' ORDER BY seq LIMIT ? OFFSET ?")
                .param(roomId).param(limit).param(offset).query((rs, i) -> read(rs)).list();
    }

    /** Up to `limit` lines with seq above `afterSeq`, oldest first, quiet ones included. For exports, a batch at a time. */
    public List<Event> after(UUID roomId, long afterSeq, int limit) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND seq > ? ORDER BY seq LIMIT ?")
                .param(roomId).param(afterSeq).param(limit).query((rs, i) -> read(rs)).list();
    }

    /** The newest lines of the log, and the event that caused the room's current version (null without history). */
    public record Recent(List<Event> log, Event last) {
    }

    /**
     * recent() and last() in one statement, for a snapshot that needs both. The newest event
     * may be a QUIET one the log leaves out, so it is read on its own and the two are merged.
     */
    public Recent recentAndLast(UUID roomId, int limit) {
        Event[] last = new Event[1];
        List<Event> log = new java.util.ArrayList<>();
        jdbc.sql("""
                (SELECT *, true AS newest FROM room_events WHERE room_id = :room ORDER BY seq DESC LIMIT 1)
                UNION ALL
                (SELECT *, false AS newest FROM room_events WHERE room_id = :room AND kind <> 'QUIET' ORDER BY seq DESC LIMIT :limit)""")
                .param("room", roomId).param("limit", limit).query((rs, i) -> {
                    Event e = read(rs);
                    if (rs.getBoolean("newest")) last[0] = e;
                    else log.add(e);
                    return null;
                }).list();
        log.sort(java.util.Comparator.comparingLong(Event::seq));
        return new Recent(List.copyOf(log), last[0]);
    }

    /** The newest event, which caused the room's current version. Null for a room with no history. */
    public Event last(UUID roomId) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? ORDER BY seq DESC LIMIT 1").param(roomId)
                .query((rs, i) -> read(rs)).optional().orElse(null);
    }

    /** True if every event has its `action`: history recorded since version 3 of the schema. */
    public boolean structured(UUID roomId) {
        return jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM room_events WHERE room_id = ? AND data->>'action' IS NULL)")
                .param(roomId).query(Boolean.class).single();
    }

    /** Every change to who was in the room, up to and including one event. */
    public List<Event> rosterChanges(UUID roomId, long upTo) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND seq <= ? AND data->>'action' IN ('join', 'participant.status') ORDER BY seq")
                .param(roomId).param(upTo).query((rs, i) -> read(rs)).list();
    }

    /** Everyone whose joining the structured history recorded (since schema version 3). */
    public Set<UUID> joinsRecorded(UUID roomId) {
        return jdbc.sql("SELECT DISTINCT (data->>'participantId')::uuid FROM room_events WHERE room_id = ? AND data->>'action' = 'join' AND data->>'participantId' IS NOT NULL")
                .param(roomId).query(UUID.class).set();
    }

    public Optional<Event> find(UUID roomId, long seq) {
        return jdbc.sql("SELECT * FROM room_events WHERE room_id = ? AND seq = ?").param(roomId).param(seq).query((rs, i) -> read(rs)).optional();
    }

    /** One row of room_events. Public for exports that stream rows themselves. */
    public Event read(ResultSet rs) throws SQLException {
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
