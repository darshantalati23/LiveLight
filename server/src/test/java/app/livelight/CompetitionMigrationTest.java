package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import app.livelight.support.ServerTest;

class CompetitionMigrationTest extends ServerTest {

    @Test
    void flywayKeepsAnExistingRoomItsAnswerScoreAndReversal() throws Exception {
        String schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        var config = Flyway.configure().dataSource(DB.url(), DB.user(), DB.password()).schemas(schema);
        config.target("1").load().migrate();
        try (var connection = DriverManager.getConnection(DB.url(), DB.user(), DB.password())) {
            connection.setSchema(schema);
            try (var sql = connection.createStatement()) {
                sql.execute("""
                        INSERT INTO rooms (id, code, name, status, capacity, late_join, require_approval, leaderboard, spectators,
                                           question_seconds, answer_seconds, recovery_key_hash, created_at, expires_at)
                        VALUES ('00000000-0000-0000-0000-000000000001', 'MIGRA', 'Existing quiz', 'LIVE', 10, true, false,
                                'live', true, 10, 10, 'fixture', now(), now() + interval '30 days');
                        INSERT INTO stages SELECT '00000000-0000-0000-0000-000000000002', id, 1, 'Main round', 5, 10, -5, 5 FROM rooms;
                        INSERT INTO participants (id, room_id, name, name_key, status, joined_at)
                        SELECT '00000000-0000-0000-0000-000000000003', id, 'Asha', 'asha', 'ACTIVE', now() FROM rooms;
                        INSERT INTO rounds SELECT '00000000-0000-0000-0000-000000000004', room_id, id, 1, false, now() FROM stages;
                        INSERT INTO attempts
                        SELECT '00000000-0000-0000-0000-000000000005', room_id, id, 1, 'RESOLVED', 'CORRECT', now() FROM rounds;
                        UPDATE rooms SET current_attempt_id = '00000000-0000-0000-0000-000000000005';
                        INSERT INTO buzzes
                        SELECT '00000000-0000-0000-0000-000000000006', room_id, (SELECT id FROM attempts), id, 60, now(), 'CORRECT', 10, now()
                        FROM participants;
                        INSERT INTO score_entries (id, room_id, seq, participant_id, stage_id, question_number, buzz_id, action, delta, created_at)
                        SELECT '00000000-0000-0000-0000-000000000007', room_id, 1, participant_id, (SELECT id FROM stages), 1, id, 'correct', 10, now()
                        FROM buzzes;
                        INSERT INTO score_entries (id, room_id, seq, participant_id, stage_id, question_number, reverses_id, action, delta, created_at)
                        SELECT gen_random_uuid(), room_id, 2, participant_id, stage_id, 1, id, 'undo', -10, now()
                        FROM score_entries
                        """);
                config.target("2").load().migrate();
                try (var rows = sql.executeQuery("""
                        SELECT r.participation, s.status, a.mode, b.position, b.participant_id = b.contestant_id AS same_owner,
                               count(e.*) AS entries, sum(e.delta) AS total
                        FROM rooms r JOIN stages s ON s.room_id = r.id JOIN attempts a ON a.id = r.current_attempt_id
                        JOIN buzzes b ON b.attempt_id = a.id
                        JOIN score_entries e ON e.stage_id = s.id AND e.round_id = a.round_id AND e.contestant_id = b.contestant_id
                        GROUP BY r.participation, s.status, a.mode, b.position, same_owner
                        """)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("participation")).isEqualTo("individual");
                    assertThat(rows.getString("status")).isEqualTo("ACTIVE");
                    assertThat(rows.getString("mode")).isEqualTo("classic");
                    assertThat(rows.getInt("position")).isEqualTo(1);
                    assertThat(rows.getBoolean("same_owner")).isTrue();
                    assertThat(rows.getInt("entries")).isEqualTo(2);
                    assertThat(rows.getInt("total")).isZero();
                }
            } finally {
                // The name contains only the fixed prefix and the hexadecimal UUID made above.
                try (var cleanup = connection.createStatement()) {
                    cleanup.execute("DROP SCHEMA " + schema + " CASCADE");
                }
            }
        }
    }
}
