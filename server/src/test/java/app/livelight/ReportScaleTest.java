package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

import app.livelight.support.Browser;
import app.livelight.support.ServerTest;
import tools.jackson.databind.JsonNode;

/**
 * LL-005. Reports read at most 50,000 answers until Phase 5, so totals, accuracy, tallies and
 * downloads were wrong past that size. The answers here are written straight into the tables,
 * as the real commands would write them, because playing 50,001 questions would take hours.
 */
class ReportScaleTest extends ServerTest {

    /**
     * Adds `count` judged answers by one player, each a question of its own, opened one millisecond
     * after the one before, with the ledger entry a judgement makes. Set-based: a few seconds.
     */
    private void seed(Game game, String player, int from, int count, String result, int points) {
        // In chunks: one statement for 50,000 rows can outlast the 30-second socket timeout on a busy machine.
        for (int start = from; start < from + count; start += 10_000) seedChunk(game, player, start, Math.min(10_000, from + count - start), result, points);
    }

    private void seedChunk(Game game, String player, int from, int count, String result, int points) {
        jdbc.sql("""
                WITH room AS (SELECT r.id AS room_id, s.id AS stage_id, p.id AS player
                              FROM rooms r JOIN stages s ON s.room_id = r.id AND s.ordinal = 1 JOIN participants p ON p.room_id = r.id AND p.name = ?
                              WHERE r.code = ?),
                     seed AS (SELECT n, gen_random_uuid() AS round_id, gen_random_uuid() AS attempt_id, gen_random_uuid() AS buzz_id
                              FROM generate_series(?, ? - 1) n),
                     rounds_in AS (INSERT INTO rounds (id, room_id, stage_id, question_number, practice, created_at)
                                   SELECT round_id, room_id, stage_id, 1000 + n, false, now() FROM seed, room RETURNING id),
                     attempts_in AS (INSERT INTO attempts (id, room_id, round_id, number, status, outcome, opened_at, mode)
                                     SELECT attempt_id, room_id, round_id, 1, 'RESOLVED', ?, timestamptz '2026-01-01' + n * interval '1 millisecond', 'classic'
                                     FROM seed, room RETURNING id),
                     buzzes_in AS (INSERT INTO buzzes (id, room_id, attempt_id, participant_id, contestant_id, offset_ms, accepted_at, result, points, judged_at, mode, position)
                                   SELECT buzz_id, room_id, attempt_id, player, player, 120, now(), ?, ?, now(), 'classic', 1 FROM seed, room RETURNING id)
                INSERT INTO score_entries (id, room_id, seq, participant_id, contestant_id, stage_id, round_id, question_number, buzz_id, action, delta, created_at)
                SELECT gen_random_uuid(), room_id, 100000 + n, player, player, stage_id, round_id, 1000 + n, buzz_id, lower(?), ?, now() FROM seed, room""")
                .param(player).param(game.code).param(from).param(from + count).param(result).param(result).param(points).param(result).param(points)
                .update();
    }

    private static JsonNode report(Game game) {
        Browser.Response r = game.hostBrowser.get("/rooms/" + game.code + "/report");
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private static long lines(String csv) {
        return csv.lines().count() - 1;
    }

    @Test
    void reportsAndDownloadsCountEveryAnswerPastFiftyThousand() {
        Game game = new Game();
        game.playing("Asha");
        game.playing("Bilal");
        game.start();
        seed(game, "Asha", 0, 49_999, "INCORRECT", -5);

        JsonNode r = report(game);
        assertThat(r.at("/totals/buzzes").intValue()).isEqualTo(49_999);
        assertThat(r.at("/totals/incorrect").intValue()).isEqualTo(49_999);
        // On screen: the first 5,000 lines, and it says there are more. The numbers are not limited.
        assertThat(r.path("answers").size()).isEqualTo(5_000);
        assertThat(r.path("truncated").booleanValue()).isTrue();

        seed(game, "Asha", 49_999, 1, "INCORRECT", -5);
        r = report(game);
        assertThat(r.at("/totals/buzzes").intValue()).isEqualTo(50_000);
        assertThat(lines(game.hostBrowser.download("/rooms/" + game.code + "/export/answers.csv"))).isEqualTo(50_000);

        // The 50,001st answer, the last one made, is the only correct one and Bilal's: it changes accuracy, standings and counts.
        seed(game, "Bilal", 50_000, 1, "CORRECT", 10);
        r = report(game);
        assertThat(r.at("/totals/buzzes").intValue()).isEqualTo(50_001);
        assertThat(r.at("/totals/correct").intValue()).isEqualTo(1);
        assertThat(r.at("/totals/questionsAnswered").intValue()).isEqualTo(50_001);
        JsonNode bilal = null;
        for (JsonNode p : r.path("people")) if (p.path("name").stringValue().equals("Bilal")) bilal = p;
        assertThat(bilal.at("/counts/correct").intValue()).isEqualTo(1);
        assertThat(bilal.path("points").longValue()).isEqualTo(10);
        assertThat(r.at("/standings/0/name").stringValue()).isEqualTo("Bilal");
        assertThat(r.at("/standings/1/score").longValue()).isEqualTo(-250_000);

        // Downloads hold every line, the last one included.
        String answers = game.hostBrowser.download("/rooms/" + game.code + "/export/answers.csv");
        assertThat(lines(answers)).isEqualTo(50_001);
        assertThat(answers.lines().reduce((a, b) -> b).orElseThrow()).contains("Bilal", "correct");
        assertThat(lines(game.hostBrowser.download("/rooms/" + game.code + "/export/scores.csv"))).isEqualTo(50_001);
        JsonNode full = tools.jackson.databind.json.JsonMapper.builder().build().readTree(game.hostBrowser.download("/rooms/" + game.code + "/export/report.json"));
        assertThat(full.path("answers").size()).isEqualTo(50_001);
        assertThat(full.path("ledger").size()).isEqualTo(50_001);
        assertThat(full.path("truncated").booleanValue()).isFalse();
        assertThat(full.path("totals")).isEqualTo(r.path("totals"));
        assertThat(full.at("/answers/50000/participant").stringValue()).isEqualTo("Bilal");
        assertThat(game.hostBrowser.download("/rooms/" + game.code + "/export/standings.csv")).contains("1,Bilal,10");
    }

    @Test
    void reportsStillMatchTheLedgerWhileSomeoneScores() {
        Game game = new Game(Map.of("questions", 50));
        var asha = game.playing("Asha");
        game.start();
        for (int q = 0; q < 3; q++) {
            String attempt = game.arm();
            ok(buzz(asha, attempt));
            ok(game.judge(attempt, "correct"));
            game.next(attempt);
        }
        // One consistent read: the totals agree with the ledger lines next to them.
        JsonNode r = report(game);
        long ledger = 0;
        for (JsonNode line : r.path("ledger")) ledger += line.path("delta").intValue();
        assertThat(r.at("/standings/0/score").longValue()).isEqualTo(ledger).isEqualTo(30);
    }
}
