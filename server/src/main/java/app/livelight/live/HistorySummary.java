package app.livelight.live;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The counts a live snapshot shows, read in one statement instead of one each.
 *
 * Phase 5 first read these separately (ledger size, judged questions, the active stage's
 * outcomes, each player's presses), and the extra round trips made several short events
 * running at once slower than Phase 4 (docs/performance-results.md). PostgreSQL still adds
 * them up from the tables every time: nothing here is stored, so nothing can drift.
 */
@Component
class HistorySummary {

    /**
     * @param scoreCount      ledger entries in the room
     * @param judgedQuestions questions outside practice with any judged answer, in every stage
     * @param outcomes        "answered" or "missed" by question number, for one stage
     * @param presses         each player's accepted presses outside practice
     */
    record Counts(long scoreCount, int judgedQuestions, Map<Integer, String> outcomes, Map<UUID, Long> presses) {
    }

    private final JdbcClient jdbc;

    HistorySummary(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param stageId whose outcomes to report: the active stage
     * @param desk    read what organisers see (ledger size, judged questions, outcomes)
     * @param players read what players see (their presses)
     */
    Counts read(UUID roomId, UUID stageId, boolean desk, boolean players) {
        if (!desk && !players) return new Counts(0, 0, Map.of(), Map.of());
        // Per question: was any answer right, was any attempt settled, was anything judged.
        // bool_or ignores the nulls a question without presses brings, hence the coalesce below.
        String questions = """
                q AS (SELECT d.stage_id, d.question_number,
                             bool_or(b.result IN ('CORRECT', 'PARTIAL')) AS answered,
                             bool_or(a.status = 'RESOLVED') AS resolved,
                             bool_or(b.result IS NOT NULL) AS judged
                      FROM rounds d JOIN attempts a ON a.round_id = d.id LEFT JOIN buzzes b ON b.attempt_id = a.id
                      WHERE d.room_id = :room AND NOT d.practice GROUP BY d.stage_id, d.question_number)""";
        String presses = """
                p AS (SELECT b.participant_id, count(*) AS n
                      FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id
                      WHERE d.room_id = :room AND NOT d.practice GROUP BY b.participant_id)""";
        String deskColumns = """
                (SELECT count(*) FROM score_entries WHERE room_id = :room) AS score_count,
                (SELECT count(*) FROM q WHERE judged) AS judged,
                (SELECT array_agg(question_number ORDER BY question_number) FROM q WHERE stage_id = :stage AND answered) AS answered,
                (SELECT array_agg(question_number ORDER BY question_number) FROM q
                 WHERE stage_id = :stage AND NOT coalesce(answered, false) AND coalesce(resolved, false)) AS missed""";
        String playerColumns = """
                (SELECT array_agg(participant_id ORDER BY participant_id) FROM p) AS players,
                (SELECT array_agg(n ORDER BY participant_id) FROM p) AS presses""";
        String sql = "WITH " + (desk && players ? questions + ", " + presses : desk ? questions : presses)
                + " SELECT " + (desk && players ? deskColumns + ", " + playerColumns : desk ? deskColumns : playerColumns);
        return jdbc.sql(sql).param("room", roomId).param("stage", stageId).query((rs, i) -> counts(rs, desk, players)).single();
    }

    private static Counts counts(ResultSet rs, boolean desk, boolean players) throws SQLException {
        Map<Integer, String> outcomes = new TreeMap<>();
        Map<UUID, Long> presses = new HashMap<>();
        if (desk) {
            for (Object q : values(rs.getArray("answered"))) outcomes.put(((Number) q).intValue(), "answered");
            for (Object q : values(rs.getArray("missed"))) outcomes.put(((Number) q).intValue(), "missed");
        }
        if (players) {
            Object[] who = values(rs.getArray("players"));
            Object[] n = values(rs.getArray("presses"));
            for (int i = 0; i < who.length; i++) presses.put((UUID) who[i], ((Number) n[i]).longValue());
        }
        return new Counts(desk ? rs.getLong("score_count") : 0, desk ? rs.getInt("judged") : 0, outcomes, presses);
    }

    private static Object[] values(Array array) throws SQLException {
        return array == null ? new Object[0] : (Object[]) array.getArray();
    }
}
