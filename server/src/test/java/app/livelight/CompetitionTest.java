package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.Environment;

import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.Live.Ack;
import app.livelight.support.ServerTest;

/** The rules of play, through real sockets and a real database. */
class CompetitionTest extends ServerTest {

    // ---- Buzzing ----

    @Test
    void pressesOutsideAnOpenBuzzerAreRefused() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        game.start();
        assertThat(buzz(asha, null).code()).isEqualTo("BUZZER_CLOSED");

        String first = game.arm();
        ok(game.host.send("round.close", first, Map.of()));
        assertThat(buzz(asha, first).code()).isEqualTo("BUZZER_CLOSED");

        game.next(first);
        String second = game.arm();
        assertThat(buzz(asha, first).code()).as("late press from question 1").isEqualTo("STALE_ROUND");
        assertThat(game.count("buzzes")).isZero();
        ok(buzz(asha, second));
    }

    @Test
    void aRepeatedCommandHasOneEffectAndAReusedIdIsRefused() {
        Game game = new Game();
        String asha = game.playing("Asha").first().at("/me/id").stringValue();
        Map<String, ?> bonus = Map.of("participantId", asha, "delta", 5, "action", "bonus", "note", "");
        UUID id = UUID.randomUUID();
        Ack first = game.host.send(id, "score.adjust", null, bonus);
        Ack again = game.host.send(id, "score.adjust", null, bonus);
        ok(first);
        assertThat(again).isEqualTo(new Ack(true, first.code(), true, first.roomVersion()));
        assertThat(game.host.send(id, "score.undo", null, Map.of("entryId", asha)).code()).isEqualTo("COMMAND_ID_CONFLICT");
        assertThat(game.score("Asha")).isEqualTo(5);
    }

    @Test
    void aWrongAnswerSitsOutWhenTheQuestionReopens() {
        Game game = new Game();
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        game.start();
        String first = game.arm();
        ok(buzz(asha, first));
        ok(game.judge(first, "incorrect"));
        assertThat(game.score("Asha")).isEqualTo(-5);
        ok(game.host.send("round.reopen", first, Map.of()));
        String second = game.host.until(s -> s.at("/game/round/attempt").intValue() == 2).at("/game/round/id").stringValue();
        assertThat(buzz(asha, second).code()).isEqualTo("NOT_ELIGIBLE");
        ok(buzz(bilal, second));
        ok(game.judge(second, "correct"));
        assertThat(game.host.send("round.reopen", second, Map.of()).code()).isEqualTo("NOT_ALLOWED_NOW");
        assertThat(game.score("Bilal")).isEqualTo(10);
    }

    @Test
    void aPausedRoomRefusesPresses() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        ok(game.host.send("event.pause", null, Map.of("paused", true)));
        assertThat(buzz(asha, attempt).code()).isEqualTo("PAUSED");
        ok(game.host.send("event.pause", null, Map.of("paused", false)));
        ok(buzz(asha, attempt));
    }

    // ---- Scoring ----

    @Test
    void scoresAreCorrectedByAddingNeverByRewriting() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        ok(buzz(asha, attempt));
        ok(game.judge(attempt, "correct"));
        assertThat(game.judge(attempt, "correct").code()).isEqualTo("ALREADY_DONE");

        String entry = game.host.until(s -> s.path("scores").size() == 1).at("/scores/0/id").stringValue();
        ok(game.host.send("score.undo", null, Map.of("entryId", entry)));
        assertThat(game.host.send("score.undo", null, Map.of("entryId", entry)).code()).isEqualTo("ALREADY_DONE");
        assertThat(game.score("Asha")).isZero();
        assertThat(game.count("score_entries")).isEqualTo(2);

        String id = asha.first().at("/me/id").stringValue();
        ok(game.host.send("score.adjust", null, Map.of("participantId", id, "delta", -30, "action", "penalty", "note", "Phone rang")));
        assertThat(game.score("Asha")).isEqualTo(-30);
        assertThat(game.host.send("score.adjust", null, Map.of("participantId", id, "delta", 99999999, "action", "bonus", "note", "")).code())
                .isEqualTo("INVALID");
    }

    @Test
    void practiceChangesNoScoreAndUsesNoQuestion() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        ok(game.host.send("round.arm", null, Map.of("practice", true)));
        String attempt = game.host.untilPhase("armed").at("/game/round/id").stringValue();
        ok(buzz(asha, attempt));
        ok(game.host.send("judge", attempt, Map.of("result", "correct", "points", 50)));
        assertThat(game.host.send("event.start").code()).isEqualTo("NOT_ALLOWED_NOW");
        ok(game.host.send("round.next", attempt, Map.of()));
        game.start();
        game.host.untilPhase("ready");
        game.arm();
        assertThat(game.host.first().at("/game/round/question").intValue()).isEqualTo(1);
        assertThat(game.count("score_entries")).isZero();
    }

    @Test
    void aFinishedRoomRefusesPlayButAllowsScoreFixes() {
        Game game = new Game(Map.of("leaderboard", "hidden"));
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        ok(buzz(asha, attempt));
        ok(game.host.send("event.finish"));
        assertThat(game.judge(attempt, "correct").code()).isEqualTo("FINISHED");
        assertThat(game.host.send("round.arm", null, Map.of("practice", false)).code()).isEqualTo("FINISHED");
        assertThat(buzz(asha, attempt).code()).isEqualTo("FINISHED");
        assertThat(browser().join(game.code, "Late").code()).isEqualTo("FINISHED");
        ok(game.host.send("score.adjust", null, Map.of("participantId", asha.first().at("/me/id").stringValue(),
                "delta", 7, "action", "correction", "note", "")));
        assertThat(game.score("Asha")).as("final scores are public").isEqualTo(7);
    }

    // ---- Timers ----

    @Test
    void theServerClosesTheBuzzerEvenWithTheHostGone() {
        Game game = new Game(Map.of("questionSeconds", 20));
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        game.host.drop();
        clock.advance(Duration.ofSeconds(21));
        assertThat(buzz(asha, attempt).code()).isEqualTo("BUZZER_CLOSED");
        assertThat(asha.untilPhase("resolved").at("/game/round/outcome").stringValue()).isEqualTo("unanswered");
    }

    @Test
    void pausingHoldsTheTimer() {
        Game game = new Game(Map.of("questionSeconds", 20));
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        ok(game.host.send("event.pause", null, Map.of("paused", true)));
        clock.advance(Duration.ofMinutes(5));
        ok(game.host.send("event.pause", null, Map.of("paused", false)));
        ok(buzz(asha, attempt));
    }

    // ---- Failure and recovery ----

    @Test
    void aFailedWriteChangesNothingAndTheSamePressCanBeRetried() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        UUID id = UUID.randomUUID();
        jdbc.sql("ALTER TABLE buzzes ADD CONSTRAINT test_failure CHECK (false) NOT VALID").update();
        try {
            assertThat(asha.send(id, "buzz", attempt, Map.of()).code()).isEqualTo("SERVICE_UNAVAILABLE");
        } finally {
            jdbc.sql("ALTER TABLE buzzes DROP CONSTRAINT test_failure").update();
        }
        // The winning update had already run; it must have been rolled back with the rest.
        assertThat(jdbc.sql("SELECT status FROM attempts WHERE id = ?::uuid").param(attempt).query(String.class).single()).isEqualTo("ARMED");
        Ack retry = asha.send(id, "buzz", attempt, Map.of());
        assertThat(retry.accepted()).isTrue();
        assertThat(retry.duplicate()).isFalse();
    }

    @Test
    void aPlayerWhoDropsOutComesBackToTheCurrentState() {
        Game game = new Game();
        Browser ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant"), bilal = game.playing("Bilal");
        game.start();
        String first = game.arm();
        game.host.until(s -> s.at("/people/0/connected").asBoolean(false));
        asha.drop();
        game.host.until(s -> !s.at("/people/0/connected").asBoolean(true));

        ok(buzz(bilal, first));
        ok(game.judge(first, "correct"));
        game.next(first);
        String second = game.arm();

        Live back = ashaBrowser.live(game.code, "participant");
        var state = back.first();
        assertThat(state.at("/game/round/id").stringValue()).isEqualTo(second);
        assertThat(state.at("/game/standings/0/name").stringValue()).isEqualTo("Bilal");
        assertThat(buzz(back, first).code()).isEqualTo("STALE_ROUND");
        ok(buzz(back, second));
    }

    @Test
    void aRestartedServerContinuesTheSameGame() {
        Game game = new Game();
        Browser ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant");
        game.start();
        String attempt = game.arm();
        UUID pressId = UUID.randomUUID();
        ok(asha.send(pressId, "buzz", attempt, Map.of()));

        // A second application on the same database knows only what was committed.
        try (var restarted = new SpringApplicationBuilder(LiveLightApplication.class).run("--server.port=0", "--spring.data.redis.url=" + REDIS,
                "--spring.datasource.url=" + DB.url(), "--spring.datasource.username=" + DB.user(), "--spring.datasource.password=" + DB.password())) {
            int newPort = restarted.getBean(Environment.class).getRequiredProperty("local.server.port", Integer.class);
            Live hostAgain = game.hostBrowser.movedTo(newPort).live(game.code, "host");
            Live ashaAgain = ashaBrowser.movedTo(newPort).live(game.code, "participant");
            assertThat(hostAgain.first().at("/game/round/buzz/name").stringValue()).isEqualTo("Asha");
            assertThat(ashaAgain.send(pressId, "buzz", attempt, Map.of()).duplicate()).isTrue();
            ok(hostAgain.send("judge", attempt, Map.of("result", "correct")));
        }
        assertThat(game.score("Asha")).isEqualTo(10);
        assertThat(game.count("buzzes")).isEqualTo(1);
    }
}
