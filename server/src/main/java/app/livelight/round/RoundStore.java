package app.livelight.round;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.time.Instant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import app.livelight.room.Room;

@Repository
public class RoundStore {

    private final JdbcClient jdbc;

    RoundStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The room's current attempt, or null between questions. */
    public Attempt current(Room room) {
        if (room.currentAttemptId() == null) return null;
        return jdbc.sql("""
                SELECT a.*, d.question_number, d.practice, d.stage_id, b.id AS buzz_id, b.participant_id, b.contestant_id,
                       b.position, b.offset_ms, b.result, b.points
                FROM attempts a JOIN rounds d ON d.id = a.round_id
                LEFT JOIN buzzes b ON b.attempt_id = a.id AND b.position = a.answer_position AND a.status <> 'CAPTURING'
                WHERE a.id = ?""").param(room.currentAttemptId())
                .query((rs, i) -> {
                    UUID buzzId = rs.getObject("buzz_id", UUID.class);
                    Attempt.Buzz buzz = buzzId == null ? null : mapBuzz(rs);
                    return new Attempt(rs.getObject("id", UUID.class), rs.getObject("round_id", UUID.class),
                            rs.getInt("question_number"), rs.getBoolean("practice"), rs.getInt("number"),
                            Attempt.Status.valueOf(rs.getString("status")), rs.getString("outcome"),
                            instant(rs, "opened_at"), buzz, rs.getString("mode"), rs.getObject("stage_id", UUID.class));
                }).single();
    }

    /** Contestants who used their chance. Classic retains its incorrect-only exclusion. */
    public Set<UUID> excluded(UUID roundId) {
        return jdbc.sql("""
                SELECT b.contestant_id FROM buzzes b JOIN attempts a ON a.id = b.attempt_id
                WHERE a.round_id = ? AND (b.result = 'INCORRECT' OR (a.mode = 'rebound' AND b.result = 'PASS'))
                """).param(roundId).query(UUID.class).set();
    }

    public List<Attempt.Buzz> queue(UUID attemptId) {
        return jdbc.sql("SELECT *, id AS buzz_id FROM buzzes WHERE attempt_id = ? ORDER BY position")
                .param(attemptId).query((rs, i) -> mapBuzz(rs)).list();
    }

    public record Previous(int number, String outcome, UUID participantId, UUID contestantId) {}

    public List<Previous> previous(Attempt attempt) {
        return jdbc.sql("""
                SELECT a.number, a.outcome, b.participant_id, b.contestant_id
                FROM attempts a LEFT JOIN buzzes b ON b.attempt_id = a.id AND b.position = a.answer_position
                WHERE a.round_id = ? AND a.number < ? ORDER BY a.number
                """).param(attempt.roundId()).param(attempt.number()).query((rs, i) ->
                new Previous(rs.getInt("number"), rs.getString("outcome"), rs.getObject("participant_id", UUID.class),
                        rs.getObject("contestant_id", UUID.class))).list();
    }

    /**
     * How each question of one stage ended, for the host's progress rail: "answered" if any
     * answer was judged correct or partial, "missed" if an attempt was resolved without one.
     * Questions still open, or never opened, are absent. At most one row per question.
     */
    public Map<Integer, String> outcomes(UUID stageId) {
        Map<Integer, String> outcomes = new TreeMap<>();
        jdbc.sql("""
                SELECT d.question_number,
                       bool_or(b.result IN ('CORRECT', 'PARTIAL')) AS answered, bool_or(a.status = 'RESOLVED') AS resolved
                FROM rounds d JOIN attempts a ON a.round_id = d.id LEFT JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.stage_id = ? AND NOT d.practice GROUP BY d.question_number""").param(stageId)
                .query((rs, i) -> {
                    if (rs.getBoolean("answered")) outcomes.put(rs.getInt("question_number"), "answered");
                    else if (rs.getBoolean("resolved")) outcomes.put(rs.getInt("question_number"), "missed");
                    return null;
                }).list();
        return outcomes;
    }

    /** Distinct questions, over every stage, with at least one judged answer. Practice is not counted. */
    public int judgedQuestions(UUID roomId) {
        return jdbc.sql("""
                SELECT count(DISTINCT (d.stage_id, d.question_number)) FROM rounds d JOIN attempts a ON a.round_id = d.id
                JOIN buzzes b ON b.attempt_id = a.id WHERE d.room_id = ? AND NOT d.practice AND b.result IS NOT NULL""")
                .param(roomId).query(Integer.class).single();
    }

    /** Each player's accepted presses outside practice, counted by PostgreSQL rather than from the event history. */
    public Map<UUID, Long> buzzCounts(UUID roomId) {
        Map<UUID, Long> counts = new HashMap<>();
        jdbc.sql("""
                SELECT b.participant_id, count(*) AS n FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.room_id = ? AND NOT d.practice GROUP BY b.participant_id""").param(roomId)
                .query((rs, i) -> counts.put(rs.getObject("participant_id", UUID.class), rs.getLong("n"))).list();
        return counts;
    }

    private static Attempt.Buzz mapBuzz(ResultSet rs) throws SQLException {
        return new Attempt.Buzz(rs.getObject("buzz_id", UUID.class), rs.getObject("participant_id", UUID.class),
                rs.getLong("offset_ms"), rs.getString("result"), rs.getObject("points", Integer.class),
                rs.getObject("contestant_id", UUID.class), rs.getInt("position"));
    }

    UUID insertRound(Room room, UUID stageId, boolean practice, Instant now) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO rounds (id, room_id, stage_id, question_number, practice, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                .param(id).param(room.id()).param(stageId).param(room.questionNumber()).param(practice).param(time(now)).update();
        return id;
    }

    void openAttempt(UUID roomId, UUID roundId, int number, Instant now, String mode) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO attempts (id, room_id, round_id, number, status, opened_at, mode) VALUES (?, ?, ?, ?, 'ARMED', ?, ?)")
                .param(id).param(roomId).param(roundId).param(number).param(time(now)).param(mode).update();
        jdbc.sql("UPDATE rooms SET current_attempt_id = ? WHERE id = ?").param(id).param(roomId).update();
    }

    /**
     * Picks the winner. Only one transaction can move an attempt from ARMED to
     * BUZZED; anyone later matches no row. The room lock already makes this
     * safe. The condition keeps it safe if a future caller forgets the lock.
     */
    boolean claim(UUID attemptId) {
        return jdbc.sql("UPDATE attempts SET status = 'BUZZED' WHERE id = ? AND status = 'ARMED'").param(attemptId).update() == 1;
    }

    void insertBuzz(UUID roomId, UUID attemptId, UUID participantId, long offsetMs, Instant now) {
        insertBuzz(roomId, attemptId, participantId, participantId, offsetMs, now, "classic", 1);
    }

    void insertBuzz(UUID roomId, UUID attemptId, UUID participantId, UUID contestantId, long offsetMs, Instant now, String mode, int position) {
        jdbc.sql("""
                INSERT INTO buzzes (id, room_id, attempt_id, participant_id, offset_ms, accepted_at, contestant_id, mode, position)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(UUID.randomUUID()).param(roomId).param(attemptId).param(participantId).param(offsetMs).param(time(now))
                .param(contestantId).param(mode).param(position).update();
    }

    void startCapture(UUID attemptId) {
        jdbc.sql("UPDATE attempts SET status = 'CAPTURING' WHERE id = ? AND status = 'ARMED'").param(attemptId).update();
    }

    void answer(UUID attemptId, int position) {
        jdbc.sql("UPDATE attempts SET status = 'BUZZED', answer_position = ? WHERE id = ?").param(position).param(attemptId).update();
    }

    /** False if the answer was already judged, so a second judgement cannot overwrite the first. */
    boolean judge(UUID buzzId, String result, int points, Instant now, UUID hostId) {
        return jdbc.sql("UPDATE buzzes SET result = ?, points = ?, judged_at = ?, judged_by = ? WHERE id = ? AND result IS NULL")
                .param(result).param(points).param(time(now)).param(hostId).param(buzzId).update() == 1;
    }

    boolean judgedBy(UUID buzzId, UUID organiser) {
        return jdbc.sql("SELECT judged_by IS NOT DISTINCT FROM ? FROM buzzes WHERE id = ?").param(organiser).param(buzzId).query(Boolean.class).single();
    }

    void resolve(UUID attemptId, String outcome) {
        jdbc.sql("UPDATE attempts SET status = 'RESOLVED', outcome = ? WHERE id = ?").param(outcome).param(attemptId).update();
    }

    void leaveAttempt(UUID roomId, int nextQuestion) {
        jdbc.sql("UPDATE rooms SET current_attempt_id = NULL, question_number = ? WHERE id = ?").param(nextQuestion).param(roomId).update();
    }
}
