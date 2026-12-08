package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;
import tools.jackson.databind.JsonNode;

/** Every expected number here was worked out by hand from the moves above it. */
class ReportTest extends ServerTest {

    private static JsonNode report(Game game) {
        Browser.Response r = game.hostBrowser.get("/rooms/" + game.code + "/report");
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    private static JsonNode named(JsonNode list, String name) {
        for (JsonNode row : list) if (row.path("name").asString("").equals(name)) return row;
        throw new AssertionError(name + " is not in " + list);
    }

    private static void adjust(Game game, String contestant, int delta, String action) {
        ok(game.host.send("score.adjust", null, Map.of("contestantId", contestant, "delta", delta, "action", action, "note", "",
                "stageId", game.host.first().at("/game/stageId").stringValue())));
    }

    @Test
    void individualTotalsMatchTheLedger() {
        Game game = new Game();
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal"), chen = game.playing("Chen");
        // Practice counts for nothing.
        ok(game.host.send("round.arm", null, Map.of("practice", true)));
        String practice = game.host.untilPhase("armed").at("/game/round/id").stringValue();
        ok(buzz(chen, practice));
        ok(game.judge(practice, "correct"));
        ok(game.host.send("round.next", practice, Map.of()));
        game.start();

        String q1 = game.arm();                         // Asha wrong -5, reopened, Bilal right +10
        ok(buzz(asha, q1));
        ok(game.judge(q1, "incorrect"));
        ok(game.host.send("round.reopen", q1, Map.of()));
        String again = game.host.until(s -> s.at("/game/round/attempt").asInt(0) == 2).at("/game/round/id").stringValue();
        ok(buzz(bilal, again));
        ok(game.judge(again, "correct"));
        game.next(again);
        String q2 = game.arm();                         // Asha partial +5, undone
        ok(buzz(asha, q2));
        ok(game.judge(q2, "partial"));
        String entry = game.host.until(s -> s.path("scores").size() == 3).at("/scores/2/id").stringValue();
        ok(game.host.send("score.undo", null, Map.of("entryId", entry)));
        game.next(q2);
        String q3 = game.arm();                         // Nobody
        ok(game.host.send("round.close", q3, Map.of()));
        game.next(q3);
        String q4 = game.arm();                         // Bilal voided
        ok(buzz(bilal, q4));
        ok(game.judge(q4, "void"));
        adjust(game, game.host.first().at("/people/2/id").stringValue(), -3, "penalty");

        JsonNode r = report(game);
        assertThat(r.path("complete").booleanValue()).isTrue();
        assertThat(r.path("totals").toString()).isEqualTo("{\"questionsOpened\":4,\"questionsAnswered\":2,\"buzzes\":4,\"correct\":1,\"partial\":1,"
                + "\"incorrect\":1,\"passed\":0,\"voided\":1,\"notReached\":0,\"adjustments\":1,\"reversals\":1}");
        assertThat(named(r.path("standings"), "Bilal").path("score").intValue()).isEqualTo(10);
        assertThat(named(r.path("standings"), "Asha").path("score").intValue()).isEqualTo(-5);
        assertThat(named(r.path("standings"), "Chen").path("score").intValue()).isEqualTo(-3);
        assertThat(named(r.path("people"), "Asha").at("/counts/answered").intValue()).isEqualTo(2);
        // Only the undone one is marked, so a download does not show points that no longer count.
        assertThat(r.path("answers").findValuesAsString("undone")).containsExactly("false", "false", "true", "false");
        // A penalty is not part of what Chen earned by answering.
        assertThat(named(r.path("people"), "Chen").path("points").intValue()).isZero();
        long ledger = 0;
        for (JsonNode line : r.path("ledger")) ledger += line.path("delta").intValue();
        assertThat(ledger).isEqualTo(jdbc.sql("SELECT sum(delta) FROM score_entries e JOIN rooms r ON r.id = e.room_id WHERE r.code = ?")
                .param(game.code).query(Long.class).single()).isEqualTo(2);
    }

    private static Map<String, Object> stage(String name, String mode) {
        return Map.of("name", name, "mode", mode, "teamPolicy", "any", "questions", 3, "scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5),
                "captureMs", 300, "qualifyCount", 0);
    }

    @Test
    void teamReportsSeparateThePersonFromTheTeamAcrossStages() {
        Game game = new Game(Map.of("participation", "team", "selfSelectTeams", true, "teamNames", List.of("Reds", "Blues"),
                "stages", List.of(stage("Heats", "ranked"), stage("Final", "rebound"))));
        JsonNode teams = game.host.until(s -> s.path("teams").size() == 2).path("teams");
        Map<String, String> ids = new HashMap<>();
        for (JsonNode t : teams) ids.put(t.path("name").stringValue(), t.path("id").stringValue());
        Live asha = game.playing("Asha"), amit = game.playing("Amit"), bilal = game.playing("Bilal");
        ok(asha.send("team.select", null, Map.of("teamId", ids.get("Reds"))));
        ok(amit.send("team.select", null, Map.of("teamId", ids.get("Reds"))));
        ok(bilal.send("team.select", null, Map.of("teamId", ids.get("Blues"))));
        game.start();

        String q1 = game.arm();                         // Asha first and wrong -5, Bilal passes
        ok(buzz(asha, q1));
        ok(buzz(bilal, q1));
        String first = game.host.untilPhase("answering").at("/game/round/buzz/id").stringValue();
        ok(game.host.send("judge", q1, Map.of("result", "incorrect", "buzzId", first)));
        String second = game.host.until(s -> !s.at("/game/round/buzz/id").asString("").equals(first)).at("/game/round/buzz/id").stringValue();
        ok(game.host.send("judge", q1, Map.of("result", "pass", "buzzId", second)));
        String heats = game.host.untilPhase("resolved").at("/game/stageId").stringValue();
        ok(game.host.send("stage.complete", null, Map.of("stageId", heats)));
        String last = game.host.until(s -> s.at("/game/stageStatus").asString("").equals("completed")).at("/stages/1/id").stringValue();
        ok(game.host.send("stage.advance", null, Map.of("stageId", heats, "nextStageId", last, "contestantIds", List.copyOf(ids.values()))));

        ok(game.host.send("round.arm", null, Map.of("practice", false, "stageId", last)));
        String q2 = game.host.untilPhase("armed").at("/game/round/id").stringValue();
        ok(buzz(amit, q2));                             // Amit right for the Reds +10
        ok(game.judge(q2, "correct"));
        adjust(game, ids.get("Blues"), 4, "bonus");     // A team bonus belongs to no player
        ok(game.host.send("event.finish"));

        JsonNode r = report(game);
        assertThat(named(r.path("standings"), "Reds").path("score").intValue()).isEqualTo(5);
        assertThat(named(r.path("standings"), "Blues").path("score").intValue()).isEqualTo(4);
        assertThat(named(r.at("/stages/0/standings"), "Reds").path("score").intValue()).isEqualTo(-5);
        assertThat(named(r.at("/stages/1/standings"), "Reds").path("score").intValue()).isEqualTo(10);
        assertThat(named(r.path("people"), "Asha").path("points").intValue()).isEqualTo(-5);
        assertThat(named(r.path("people"), "Amit").path("points").intValue()).isEqualTo(10);
        assertThat(named(r.path("people"), "Bilal").path("points").intValue()).isZero();
        assertThat(r.at("/totals/passed").intValue()).isEqualTo(1);
        assertThat(r.at("/answers/1/position").intValue()).isEqualTo(2);

        String csv = game.hostBrowser.download("/rooms/" + game.code + "/export/stages.csv");
        assertThat(csv).contains("Heats,ranked,2,Reds,-5", "Final,rebound,1,Reds,10");
    }

    @Test
    void anEmptyEventHasAnEmptyReport() {
        JsonNode r = report(new Game());
        assertThat(r.path("standings").isEmpty() && r.path("ledger").isEmpty() && r.path("people").isEmpty()).isTrue();
        assertThat(r.at("/totals/questionsOpened").intValue()).isZero();
    }

    @Test
    void downloadsNeutraliseFormulasAndHoldNoCredentials() {
        Game game = new Game(Map.of("passcode", "tiger"));
        assertThat(browser().post("/rooms/" + game.code + "/participants", Map.of("name", "=HYPERLINK(1),\"x\"", "passcode", "tiger")).status()).isEqualTo(204);
        for (String file : List.of("standings.csv", "stages.csv", "roster.csv", "answers.csv", "scores.csv", "report.json", "history.json")) {
            String text = game.hostBrowser.download("/rooms/" + game.code + "/export/" + file);
            assertThat(text).as(file).isNotBlank().doesNotContain("tiger", game.recoveryKey, "$2a$", "token", game.hostBrowser.cookies.get("ll_host_" + game.code));
        }
        assertThat(game.hostBrowser.download("/rooms/" + game.code + "/export/roster.csv")).startsWith("﻿name,").contains("\"'=HYPERLINK(1),\"\"x\"\"\"");
        assertThat(game.hostBrowser.get("/rooms/" + game.code + "/export/secrets.csv").status()).isEqualTo(404);
        assertThat(browser().get("/rooms/" + game.code + "/export/roster.csv").status()).isEqualTo(401);
    }

    // ---- Replay ----

    @Test
    void replayShowsEachMomentAsItWasAndChangesNothing() {
        Game game = new Game();
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        game.start();
        String q1 = game.arm();
        ok(buzz(asha, q1));
        ok(game.judge(q1, "correct"));
        ok(game.host.send("participant.status", null, Map.of("ids", List.of(asha.first().at("/me/id").stringValue()), "status", "removed")));
        game.next(q1);
        String q2 = game.arm();
        ok(buzz(bilal, q2));
        ok(game.judge(q2, "incorrect"));
        ok(game.host.send("event.finish"));
        long version = game.host.until(s -> s.at("/game/phase").asString("").equals("finished")).at("/log").size();

        JsonNode timeline = game.hostBrowser.get("/rooms/" + game.code + "/timeline").body();
        assertThat(timeline.path("complete").booleanValue()).isTrue();
        assertThat(timeline.path("total").longValue()).isEqualTo(version);
        Map<String, JsonNode> moments = new HashMap<>();
        long previous = 0;
        for (JsonNode line : timeline.path("lines")) {
            assertThat(line.path("seq").longValue()).isGreaterThan(previous);
            previous = line.path("seq").longValue();
            moments.put(line.at("/data/action").stringValue() + line.at("/data/question").intValue(),
                    game.hostBrowser.get("/rooms/" + game.code + "/timeline/" + previous).body());
        }
        assertThat(moments.get("room.created1").path("standings").isEmpty()).isTrue();
        assertThat(moments.get("buzz1").at("/presses/0/result").isNull()).isTrue();
        assertThat(named(moments.get("buzz1").path("standings"), "Asha").path("score").intValue()).isZero();
        assertThat(moments.get("judge1").at("/presses/0/result").stringValue()).isEqualTo("correct");
        // Asha was removed later, but at this moment she was there and leading.
        assertThat(moments.get("judge1").at("/standings/0/name").stringValue()).isEqualTo("Asha");
        assertThat(moments.get("participant.status1").path("standings").size()).isEqualTo(1);
        assertThat(moments.get("event.finish2").path("standings")).isEqualTo(report(game).path("standings"));
        assertThat(game.hostBrowser.get("/rooms/" + game.code + "/timeline").body()).isEqualTo(timeline);
    }

    @Test
    void oldHistoryIsReplayedAndCalledPartial() {
        Game game = new Game();
        game.playing("Asha");
        // What an event written before this phase looks like.
        jdbc.sql("UPDATE room_events SET data = data - 'action' - 'actorId' - 'attemptId' - 'people' - 'participantId' - 'result' "
                + "WHERE room_id = (SELECT id FROM rooms WHERE code = ?)").param(game.code).update();
        JsonNode timeline = game.hostBrowser.get("/rooms/" + game.code + "/timeline").body();
        assertThat(timeline.path("complete").booleanValue()).isFalse();
        JsonNode moment = game.hostBrowser.get("/rooms/" + game.code + "/timeline/" + timeline.at("/lines/1/seq").longValue()).body();
        assertThat(moment.at("/standings/0/name").stringValue()).isEqualTo("Asha");
        assertThat(report(game).path("complete").booleanValue()).isFalse();
    }

    @Test
    void aLongHistoryComesInPages() {
        Game game = new Game();
        jdbc.sql("""
                INSERT INTO room_events SELECT room_id, 1000 + n, gen_random_uuid(), kind, null, data, created_at
                FROM room_events, generate_series(1, 2500) n WHERE room_id = (SELECT id FROM rooms WHERE code = ?)""").param(game.code).update();
        JsonNode page = game.hostBrowser.get("/rooms/" + game.code + "/timeline?from=2450").body();
        assertThat(page.path("total").intValue()).isEqualTo(2501);
        assertThat(page.path("lines").size()).isEqualTo(51);
        assertThat(game.hostBrowser.get("/rooms/" + game.code + "/timeline").body().path("lines").size()).isEqualTo(100);
    }
}
