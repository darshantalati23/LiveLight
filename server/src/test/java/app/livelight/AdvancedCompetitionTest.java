package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import app.livelight.support.Live;
import app.livelight.support.ServerTest;
import tools.jackson.databind.JsonNode;

class AdvancedCompetitionTest extends ServerTest {

    @Test
    void rankedCaptureSurvivesReconnectAndAssignsOneJudgementPerOpportunity() {
        Game game = new Game(Map.of("stages", List.of(stage("Ranked", "ranked", "any", 10)), "answerSeconds", 30));
        var ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant");
        Live bilal = game.playing("Bilal");
        Live cory = game.playing("Cory");
        game.start();
        String attempt = game.arm();
        ok(buzz(asha, attempt));
        assertThat(game.judge(attempt, "correct").code()).isEqualTo("NOT_ALLOWED_NOW");
        ok(buzz(bilal, attempt));
        assertThat(buzz(asha, attempt).code()).isEqualTo("ALREADY_DONE");
        asha.drop();
        assertThat(ashaBrowser.live(game.code, "participant").first().at("/me/queuePosition").intValue()).isEqualTo(1);
        JsonNode queue = game.host.until(s -> s.path("queue").size() == 2).path("queue");
        assertThat(queue.get(0).path("name").stringValue()).isEqualTo("Asha");
        assertThat(queue.get(1).path("name").stringValue()).isEqualTo("Bilal");
        clock.advance(Duration.ofSeconds(5));
        assertThat(buzz(cory, attempt).accepted()).isFalse();
        game.host.untilPhase("answering");
        String first = queue.get(0).path("id").stringValue();
        String second = queue.get(1).path("id").stringValue();
        ok(game.host.send("judge", attempt, Map.of("buzzId", first, "result", "incorrect")));
        assertThat(game.host.send("judge", attempt, Map.of("buzzId", first, "result", "correct")).code()).isEqualTo("ALREADY_DONE");
        assertThat(game.host.send("timer.add", attempt, Map.of("buzzId", first, "seconds", 10)).code()).isEqualTo("STALE_ROUND");
        ok(game.host.send("timer.add", attempt, Map.of("buzzId", second, "seconds", 10)));
        ok(game.host.send("judge", attempt, Map.of("buzzId", second, "result", "correct")));
        assertThat(game.score("Asha")).isEqualTo(-5);
        assertThat(game.score("Bilal")).isEqualTo(10);
        assertThat(game.count("score_entries")).isEqualTo(2);
    }

    @Test
    void rankedDeadlineIsExclusiveAndPassingTheLastOpportunityExhaustsTheQueue() throws Exception {
        Game game = new Game(Map.of("stages", List.of(stage("Boundary", "ranked", "any", 10))));
        Live first = game.playing("First"), justBefore = game.playing("Before"), boundary = game.playing("Boundary");
        game.start();
        try (var frozen = clock.freeze()) {
            String attempt = game.arm();
            ok(buzz(first, attempt));
            clock.advance(Duration.ofMillis(4_999));
            ok(buzz(justBefore, attempt));
            clock.advance(Duration.ofMillis(1));
            assertThat(buzz(boundary, attempt).code()).isEqualTo("BEATEN");
            JsonNode queue = game.host.untilPhase("answering").path("queue");
            for (var b : queue) ok(game.host.send("judge", attempt, Map.of("buzzId", b.path("id").stringValue(), "result", "pass")));
            assertThat(game.host.untilPhase("resolved").at("/game/round/outcome").stringValue()).isEqualTo("exhausted");
            assertThat(game.count("buzzes")).isEqualTo(2);
            assertThat(game.count("score_entries")).isZero();
        }
    }

    @Test
    void reboundExcludesTheWholeTeamAndRecordsTheActualContributor() {
        Game game = teamGame("rebound", "any", "Alpha", "Beta");
        Live meera = game.playing("Meera"), aarav = game.playing("Aarav"), jay = game.playing("Jay");
        String alpha = team(game, 0), beta = team(game, 1);
        assign(game, meera, alpha);
        assign(game, aarav, alpha);
        assign(game, jay, beta);
        game.start();
        assertThat(game.host.send("team.assign", null, Map.of("participantId", id(meera), "teamId", beta)).code())
                .isEqualTo("NOT_ALLOWED_NOW");
        String first = game.arm();
        ok(buzz(meera, first));
        ok(game.judge(first, "incorrect"));
        ok(game.host.send("round.reopen", first, Map.of()));
        JsonNode reopened = game.host.until(s -> s.at("/game/round/attempt").intValue() == 2);
        String second = reopened.at("/game/round/id").stringValue();
        assertThat(second).isNotEqualTo(first);
        assertThat(reopened.at("/game/round/question").intValue()).isEqualTo(1);
        assertThat(buzz(jay, first).code()).isEqualTo("STALE_ROUND");
        assertThat(buzz(aarav, second).code()).isEqualTo("NOT_ELIGIBLE");
        ok(buzz(jay, second));
        ok(game.judge(second, "correct"));
        assertThat(game.score("Alpha")).isEqualTo(-5);
        assertThat(game.score("Beta")).isEqualTo(10);
        var ledger = game.host.until(s -> s.path("scores").size() == 2).path("scores");
        assertThat(ledger.get(0).path("contestantId").stringValue()).isEqualTo(alpha);
        assertThat(ledger.get(0).path("participantId").stringValue()).isEqualTo(id(meera));
        assertThat(ledger.get(0).path("recordedBy").isString()).isTrue();
    }

    @Test
    void teamRolesAndMembershipAreEnforcedByAuthenticatedCommands() {
        for (String policy : List.of("captain", "selected")) {
            Game game = teamGame("classic", policy, "Alpha");
            Live first = game.playing("First"), second = game.playing("Second"), guest = game.playing("Guest");
            String team = team(game, 0);
            assign(game, first, team);
            assign(game, second, team);
            String otherTeam = team(teamGame("classic", "any", "Other"), 0);
            assertThat(game.host.send("team.assign", null, Map.of("participantId", id(guest), "teamId", otherTeam)).code())
                    .isEqualTo("NOT_FOUND");
            assertThat(second.send("team.captain", null, Map.of("teamId", team, "participantId", id(second))).code())
                    .isEqualTo("UNAUTHORIZED");
            assertThat(second.send("team.select", null, Map.of("teamId", team)).code()).isEqualTo("UNAUTHORIZED");
            String command = policy.equals("captain") ? "team.captain" : "team.player";
            ok(game.host.send(command, null, Map.of("teamId", team, "participantId", id(first))));
            game.start();
            String attempt = game.arm();
            assertThat(buzz(second, attempt).code()).isEqualTo("NOT_ELIGIBLE");
            assertThat(buzz(guest, attempt).code()).isEqualTo("NOT_ELIGIBLE");
            assertThat(game.host.send(command, null, Map.of("teamId", team, "participantId", id(second))).code())
                    .isEqualTo("NOT_ALLOWED_NOW");
            ok(buzz(first, attempt));
        }
    }

    @Test
    void rankedTeamQueueAndClockStayPrivateUntilApprovalAndEmptyTeamDoesNotRank() {
        Game game = new Game(Map.of("participation", "team", "teamNames", List.of("Alpha", "Empty"),
                "requireApproval", true, "stages", List.of(stage("Ranked", "ranked", "any", 10))));
        Live captain = game.playing("Captain");
        var pendingBrowser = game.player("Pending");
        Live pending = pendingBrowser.live(game.code, "participant");
        String alpha = team(game, 0);
        assign(game, captain, alpha);
        assign(game, pending, alpha);
        ok(game.host.send("participant.status", null, Map.of("ids", List.of(id(captain)), "status", "active")));
        game.start();
        String attempt = game.arm();
        ok(buzz(captain, attempt));
        var view = pendingBrowser.get("/rooms/" + game.code + "/snapshot?role=participant").body();
        assertThat(view.at("/game/phase").stringValue()).isEqualTo("lobby");
        assertThat(view.at("/game/timer").isNull()).isTrue();
        assertThat(view.at("/me/queuePosition").isNull()).isTrue();
        clock.advance(Duration.ofSeconds(5));
        String buzzId = game.host.untilPhase("answering").at("/game/round/buzz/id").stringValue();
        ok(game.host.send("judge", attempt, Map.of("buzzId", buzzId, "result", "incorrect")));
        var standings = game.host.untilPhase("resolved").at("/game/standings");
        assertThat(standings.size()).isEqualTo(1);
        assertThat(standings.get(0).path("score").intValue()).isEqualTo(-5);
        ok(game.host.send("display.set", null, Map.of("scene", "hidden")));
        assertThat(browser().get("/rooms/" + game.code + "/snapshot?role=display").body().at("/game/standings").isNull()).isTrue();
        ok(game.host.send("display.set", null, Map.of("scene", "podium", "hideScores", true)));
        ok(game.host.send("event.finish"));
        assertThat(browser().get("/rooms/" + game.code + "/snapshot?role=spectator").body().at("/game/standings").isNull()).isTrue();
    }

    @Test
    void qualificationChangesEligibilityAndCorrectionsKeepTheirOriginalStage() {
        Game game = new Game(Map.of("stages", List.of(stage("Qualifiers", "classic", "any", 7),
                stage("Final", "rebound", "any", 20)), "leaderboard", "hidden"));
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        JsonNode definitions = game.host.first().path("stages");
        String firstStage = definitions.get(0).path("id").stringValue(), finalStage = definitions.get(1).path("id").stringValue();
        game.start();
        String first = game.arm();
        ok(buzz(asha, first));
        assertThat(game.host.send("stage.complete", null, Map.of("stageId", firstStage)).code()).isEqualTo("NOT_ALLOWED_NOW");
        ok(game.judge(first, "correct"));
        String scoreId = game.host.untilPhase("resolved").at("/scores/0/id").stringValue();
        ok(game.host.send("stage.complete", null, Map.of("stageId", firstStage)));
        assertThat(game.host.send("stage.advance", null, Map.of("stageId", firstStage, "nextStageId", finalStage,
                "contestantIds", List.of(id(asha), id(asha)))).code()).isEqualTo("INVALID");
        ok(game.host.send("stage.advance", null, Map.of("stageId", firstStage, "nextStageId", finalStage, "contestantIds", List.of(id(asha)))));
        assertThat(game.host.send("round.arm", null, Map.of("stageId", firstStage, "practice", false)).code()).isEqualTo("STALE_ROUND");
        ok(game.host.send("round.arm", null, Map.of("stageId", finalStage, "practice", false)));
        String second = game.host.untilPhase("armed").at("/game/round/id").stringValue();
        assertThat(buzz(asha, first).code()).isEqualTo("STALE_ROUND");
        assertThat(buzz(bilal, second).code()).isEqualTo("NOT_ELIGIBLE");
        ok(buzz(asha, second));
        ok(game.judge(second, "correct"));
        ok(game.host.send("score.undo", null, Map.of("entryId", scoreId)));
        var host = game.host.until(s -> s.path("scores").size() == 3);
        assertThat(host.at("/game/standings/0/score").intValue()).isEqualTo(20);
        assertThat(host.at("/scores/2/stageId").stringValue()).isEqualTo(firstStage);
        assertThat(host.at("/stageBoards/" + firstStage + "/0/score").intValue()).isZero();
        var audience = browser().get("/rooms/" + game.code + "/snapshot?role=display");
        assertThat(audience.body().at("/game/standings").isNull()).isTrue();
        assertThat(audience.body().at("/game/stageStandings").isNull()).isTrue();
        assertThat(audience.body().has("stageBoards")).isFalse();
    }

    private Game teamGame(String mode, String policy, String... names) {
        return new Game(Map.of("participation", "team", "teamNames", List.of(names), "stages", List.of(stage("Teams", mode, policy, 10))));
    }

    private static Map<String, ?> stage(String name, String mode, String policy, int correct) {
        return Map.of("name", name, "mode", mode, "teamPolicy", policy, "questions", 5, "captureMs", 5000,
                "qualifyCount", 1, "scoring", Map.of("correct", correct, "incorrect", -5, "partial", 2));
    }

    private static String id(Live p) { return p.first().at("/me/id").stringValue(); }

    private static String team(Game g, int index) { return g.host.first().at("/teams/" + index + "/id").stringValue(); }

    private static void assign(Game game, Live p, String teamId) {
        ok(game.host.send("team.assign", null, Map.of("participantId", id(p), "teamId", teamId)));
    }
}
