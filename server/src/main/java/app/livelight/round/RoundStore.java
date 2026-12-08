package app.livelight.round;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.time.Instant;
import java.util.Set;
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
                SELECT a.*, d.question_number, d.practice, b.id AS buzz_id, b.participant_id, b.offset_ms, b.result, b.points
                FROM attempts a JOIN rounds d ON d.id = a.round_id LEFT JOIN buzzes b ON b.attempt_id = a.id
                WHERE a.id = ?""").param(room.currentAttemptId())
                .query((rs, i) -> {
                    UUID buzzId = rs.getObject("buzz_id", UUID.class);
                    Attempt.Buzz buzz = buzzId == null ? null : new Attempt.Buzz(buzzId,
                            rs.getObject("participant_id", UUID.class), rs.getLong("offset_ms"),
                            rs.getString("result"), rs.getObject("points", Integer.class));
                    return new Attempt(rs.getObject("id", UUID.class), rs.getObject("round_id", UUID.class),
                            rs.getInt("question_number"), rs.getBoolean("practice"), rs.getInt("number"),
                            Attempt.Status.valueOf(rs.getString("status")), rs.getString("outcome"),
                            instant(rs, "opened_at"), buzz);
                }).single();
    }

    /** Players who already answered this round's question wrongly. */
    public Set<UUID> excluded(UUID roundId) {
        return jdbc.sql("""
                SELECT b.participant_id FROM buzzes b JOIN attempts a ON a.id = b.attempt_id
                WHERE a.round_id = ? AND b.result = 'INCORRECT'""").param(roundId).query(UUID.class).set();
    }

    UUID insertRound(Room room, UUID stageId, boolean practice, Instant now) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO rounds (id, room_id, stage_id, question_number, practice, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                .param(id).param(room.id()).param(stageId).param(room.questionNumber()).param(practice).param(time(now)).update();
        return id;
    }

    void openAttempt(UUID roomId, UUID roundId, int number, Instant now) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO attempts (id, room_id, round_id, number, status, opened_at) VALUES (?, ?, ?, ?, 'ARMED', ?)")
                .param(id).param(roomId).param(roundId).param(number).param(time(now)).update();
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
        jdbc.sql("INSERT INTO buzzes (id, room_id, attempt_id, participant_id, offset_ms, accepted_at) VALUES (?, ?, ?, ?, ?, ?)")
                .param(UUID.randomUUID()).param(roomId).param(attemptId).param(participantId).param(offsetMs).param(time(now)).update();
    }

    /** False if the answer was already judged, so a second judgement cannot overwrite the first. */
    boolean judge(UUID buzzId, String result, int points, Instant now) {
        return jdbc.sql("UPDATE buzzes SET result = ?, points = ?, judged_at = ? WHERE id = ? AND result IS NULL")
                .param(result).param(points).param(time(now)).param(buzzId).update() == 1;
    }

    void resolve(UUID attemptId, String outcome) {
        jdbc.sql("UPDATE attempts SET status = 'RESOLVED', outcome = ? WHERE id = ?").param(outcome).param(attemptId).update();
    }

    void leaveAttempt(UUID roomId, int nextQuestion) {
        jdbc.sql("UPDATE rooms SET current_attempt_id = NULL, question_number = ? WHERE id = ?").param(nextQuestion).param(roomId).update();
    }
}
