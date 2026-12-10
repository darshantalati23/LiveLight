package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.List;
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

                // A Phase 2 room: a Ranked team stage with a queue, a score, a qualifier and sessions.
                sql.execute("""
                        INSERT INTO rooms (id, code, name, status, capacity, late_join, require_approval, leaderboard, spectators, question_seconds,
                                           answer_seconds, recovery_key_hash, created_at, expires_at, participation)
                        VALUES ('00000000-0000-0000-0000-0000000000a1', 'TEAMS', 'Team quiz', 'FINISHED', 10, true, false, 'live', true, 0, 0,
                                'team-key-hash', now(), timestamptz '2030-01-31 00:00Z', 'team');
                        INSERT INTO stages (id, room_id, ordinal, name, questions, points_correct, points_incorrect, points_partial, status, mode)
                        VALUES ('00000000-0000-0000-0000-0000000000a2', '00000000-0000-0000-0000-0000000000a1', 1, 'Heats', 5, 10, -5, 5, 'COMPLETED', 'ranked');
                        INSERT INTO teams (id, room_id, name, name_key) VALUES ('00000000-0000-0000-0000-0000000000a3', '00000000-0000-0000-0000-0000000000a1', 'Reds', 'reds');
                        INSERT INTO contestants (id, room_id, team_id) SELECT id, room_id, id FROM teams;
                        INSERT INTO participants (id, room_id, name, name_key, status, joined_at, team_id)
                        SELECT '00000000-0000-0000-0000-0000000000a4', room_id, 'Meera', 'meera', 'ACTIVE', now(), id FROM teams;
                        INSERT INTO rounds SELECT '00000000-0000-0000-0000-0000000000a5', room_id, id, 1, false, now() FROM stages WHERE mode = 'ranked';
                        INSERT INTO attempts (id, room_id, round_id, number, status, outcome, opened_at, mode)
                        SELECT '00000000-0000-0000-0000-0000000000a6', room_id, id, 1, 'RESOLVED', 'CORRECT', now(), 'ranked' FROM rounds
                        WHERE id = '00000000-0000-0000-0000-0000000000a5';
                        INSERT INTO buzzes (id, room_id, attempt_id, participant_id, offset_ms, accepted_at, result, points, judged_at, contestant_id, mode)
                        SELECT '00000000-0000-0000-0000-0000000000a7', room_id, id, '00000000-0000-0000-0000-0000000000a4', 5, now(), 'CORRECT', 10, now(),
                               '00000000-0000-0000-0000-0000000000a3', 'ranked' FROM attempts WHERE mode = 'ranked';
                        INSERT INTO score_entries (id, room_id, seq, participant_id, stage_id, question_number, buzz_id, action, delta, created_at, contestant_id, round_id)
                        SELECT gen_random_uuid(), room_id, 1, participant_id, '00000000-0000-0000-0000-0000000000a2', 1, id, 'correct', 10, now(), contestant_id,
                               '00000000-0000-0000-0000-0000000000a5' FROM buzzes WHERE mode = 'ranked';
                        INSERT INTO sessions (token_hash, room_id, role, participant_id, created_at, expires_at)
                        VALUES ('host-hash', '00000000-0000-0000-0000-0000000000a1', 'HOST', null, now(), now() + interval '1 day'),
                               ('player-hash', '00000000-0000-0000-0000-0000000000a1', 'PARTICIPANT', '00000000-0000-0000-0000-0000000000a4', now(), now() + interval '1 day')
                        """);
                config.target("3").load().migrate();
                try (var rows = sql.executeQuery("""
                        SELECT r.code, r.recovery_key_hash, r.owner_id, r.retention_days, r.active_at, (SELECT count(*) FROM sessions s WHERE s.room_id = r.id) AS sessions,
                               (SELECT sum(delta) FROM score_entries e WHERE e.room_id = r.id) AS total,
                               (SELECT count(*) FROM score_entries e WHERE e.room_id = r.id) AS entries
                        FROM rooms r ORDER BY r.code
                        """)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("code")).isEqualTo("MIGRA");
                    assertThat(rows.getInt("entries")).isEqualTo(2);
                    assertThat(rows.getInt("total")).isZero();
                    assertThat(rows.next()).isTrue();
                    // Still a guest room, recoverable with the same key, and kept as long as before.
                    assertThat(rows.getString("recovery_key_hash")).isEqualTo("team-key-hash");
                    assertThat(rows.getObject("owner_id")).isNull();
                    assertThat(rows.getInt("retention_days")).isEqualTo(30);
                    assertThat(rows.getTimestamp("active_at").toInstant()).isEqualTo(java.time.Instant.parse("2030-01-01T00:00:00Z"));
                    assertThat(rows.getInt("sessions")).isEqualTo(2);
                    assertThat(rows.getInt("total")).isEqualTo(10);
                }
                // V4 only adds what several replicas need, and V5 the stage rosters. The populated phase 3 data is untouched.
                config.target("latest").load().migrate();
                try (var rows = sql.executeQuery("""
                        SELECT (SELECT count(*) FROM rooms), (SELECT count(*) FROM sessions), (SELECT sum(delta) FROM score_entries),
                               (SELECT count(*) FROM outbox), (SELECT count(*) FROM jobs WHERE name = 'clean-up'),
                               (SELECT count(*) FROM stage_roster), (SELECT count(*) FROM stages WHERE completed_seq IS NOT NULL)
                        """)) {
                    rows.next();
                    assertThat(List.of(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4), rows.getInt(5))).containsExactly(2, 2, 10, 0, 1);
                    // Stages completed before V5 get no invented roster: they keep the earlier derivation (IND-07).
                    assertThat(List.of(rows.getInt(6), rows.getInt(7))).containsExactly(0, 0);
                }
                // Deleting a room still takes everything in it and nothing else.
                sql.execute("DELETE FROM rooms WHERE code = 'TEAMS'");
                try (var rows = sql.executeQuery("SELECT (SELECT count(*) FROM rooms), (SELECT count(*) FROM participants), (SELECT count(*) FROM sessions)")) {
                    rows.next();
                    assertThat(List.of(rows.getInt(1), rows.getInt(2), rows.getInt(3))).containsExactly(1, 1, 0);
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
