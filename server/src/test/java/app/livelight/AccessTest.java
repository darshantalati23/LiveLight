package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;

/** Who may do and see what. */
class AccessTest extends ServerTest {

    @Autowired
    private TransactionTemplate transaction;

    // ---- Acting as someone else ----

    @Test
    void aPlayerCannotSendHostOrServerCommands() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        for (String type : List.of("event.start", "round.arm", "judge", "score.adjust", "participant.status", "event.suspend", "room.snapshot", "timer.expired"))
            assertThat(asha.send(type).code()).as(type).isEqualTo("UNAUTHORIZED");
        assertThat(game.host.send("buzz").code()).isEqualTo("UNAUTHORIZED");
        assertThat(game.host.send("timer.expired").code()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void namingSomeoneElseInABuzzChangesNothing() {
        Game game = new Game();
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        game.start();
        String attempt = game.arm();
        ok(asha.send("buzz", attempt, Map.of("participantId", bilal.first().at("/me/id").stringValue())));
        assertThat(game.host.untilPhase("answering").at("/game/round/buzz/name").stringValue()).isEqualTo("Asha");
    }

    @Test
    void screensCannotSendCommands() {
        Game game = new Game();
        assertThat(browser().live(game.code, "display").send("event.start").code()).isEqualTo("UNAUTHORIZED");
        assertThat(browser().live(game.code, "spectator").send("buzz").code()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void theRoomCodeAloneGivesNoHostRights() {
        Game game = new Game();
        assertThat(browser().live(game.code, "host").closeCode()).isEqualTo(4401);
        assertThat(browser().live(game.code, "participant").closeCode()).isEqualTo(4401);
        assertThat(browser().live("ZZZZZ", "host").closeCode()).isEqualTo(4404);
        assertThat(browser().get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(401);
        assertThat(browser().post("/rooms/" + game.code + "/recovery-key", "{}").status()).isEqualTo(401);
    }

    @Test
    void oneRoomsCredentialsAreUselessInAnother() {
        Game mine = new Game(), theirs = new Game();
        Browser attacker = browser();
        attacker.cookies.put("ll_host_" + theirs.code, mine.hostBrowser.cookies.get("ll_host_" + mine.code));
        assertThat(attacker.get("/rooms/" + theirs.code + "/snapshot?role=host").status()).isEqualTo(401);
        assertThat(attacker.get("/hosted-rooms").body().size()).isZero();

        // Nor can a real host reach another room's people through their own room.
        String victim = theirs.playing("Asha").first().at("/me/id").stringValue();
        assertThat(mine.host.send("score.adjust", null, Map.of("participantId", victim, "delta", 5, "action", "bonus", "note", "")).code())
                .isEqualTo("NOT_FOUND");
        assertThat(mine.host.send("participant.rename", null, Map.of("participantId", victim, "name", "Hacked")).code()).isEqualTo("NOT_FOUND");
    }

    @Test
    void aSessionExpires() {
        Game game = new Game();
        Browser ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant");
        asha.first();
        clock.advance(Duration.ofDays(8));
        assertThat(asha.send("ready", null, Map.of("ready", true)).code()).as("open connection").isEqualTo("UNAUTHORIZED");
        assertThat(ashaBrowser.live(game.code, "participant").closeCode()).isEqualTo(4401);
    }

    @Test
    void recoveryReplacesEveryEarlierHost() {
        Game game = new Game();
        Browser newLaptop = browser();
        String path = "/rooms/" + game.code + "/host-sessions";
        assertThat(newLaptop.post(path, Map.of("recoveryKey", "AAAA-AAAA-AAAA-AAAA")).code()).isEqualTo("BAD_RECOVERY_KEY");
        assertThat(newLaptop.post(path, Map.of("recoveryKey", game.recoveryKey.toLowerCase().replace("-", " "))).status()).isEqualTo(204);
        assertThat(game.host.closeCode()).isEqualTo(4401);
        assertThat(game.hostBrowser.get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(401);
        newLaptop.live(game.code, "host").first();

        String newKey = newLaptop.post("/rooms/" + game.code + "/recovery-key", "{}").body().path("recoveryKey").stringValue();
        assertThat(browser().post(path, Map.of("recoveryKey", game.recoveryKey)).code()).isEqualTo("BAD_RECOVERY_KEY");
        assertThat(browser().post(path, Map.of("recoveryKey", newKey)).status()).isEqualTo(204);
    }

    @Test
    void aHostBeingReplacedCannotTakeTheNewKey() {
        Game game = new Game();
        var reply = transaction.execute(tx -> {
            jdbc.sql("SELECT 1 FROM rooms WHERE code = ? FOR UPDATE").param(game.code).query(Integer.class).single();
            jdbc.sql("UPDATE sessions SET revoked_at = now() WHERE room_id = (SELECT id FROM rooms WHERE code = ?)").param(game.code).update();
            // Not committed yet, so the old host still passes the first check, then waits for the room.
            var request = CompletableFuture.supplyAsync(() -> game.hostBrowser.post("/rooms/" + game.code + "/recovery-key", "{}"));
            while (!request.isDone() && jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Long.class).single() == 0) Thread.onSpinWait();
            return request;
        });
        assertThat(reply.join().status()).isEqualTo(401);
    }

    @Test
    void aDeletedRoomLetsItsConnectionsGo() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        asha.first();
        jdbc.sql("DELETE FROM rooms WHERE code = ?").param(game.code).update();
        asha.drop();
        assertThat(game.host.closeCode()).isEqualTo(4404);
    }

    @Test
    void guessingIsLimitedPerAddress() {
        Game game = new Game();
        Browser guesser = browser();
        String path = "/rooms/" + game.code + "/host-sessions";
        String last = "";
        // Two minutes' worth, in case the minute turns over during the test.
        for (int i = 0; i < 21 && !last.equals("RATE_LIMITED"); i++) last = guesser.post(path, Map.of("recoveryKey", "GUESS" + i)).code();
        assertThat(last).isEqualTo("RATE_LIMITED");
        assertThat(browser().post(path, Map.of("recoveryKey", game.recoveryKey)).status()).as("someone elsewhere").isEqualTo(204);
    }

    // ---- Cross-site requests and cookies ----

    @Test
    void otherWebsitesCannotUseAVisitorsCookies() {
        Game game = new Game();
        for (String origin : new String[] {null, "null", "https://evil.example", "http://localhost:" + port + ".evil.example"}) {
            game.hostBrowser.origin = origin;
            assertThat(game.hostBrowser.post("/rooms/" + game.code + "/recovery-key", "{}").code()).as("" + origin).isEqualTo("BAD_ORIGIN");
            assertThatThrownBy(() -> game.hostBrowser.live(game.code, "host")).as("" + origin).hasCauseInstanceOf(WebSocketHandshakeException.class);
        }
    }

    @Test
    void cookiesAreOutOfReachOfScriptsAndOnlyHashesAreStored() {
        Browser b = browser();
        Browser.Response created = b.post("/rooms", settings(Map.of("passcode", "owl-42")));
        assertThat(created.setCookie()).contains("HttpOnly", "SameSite=Strict", "Path=/api");
        String token = b.cookies.values().iterator().next();
        assertThat(created.text()).doesNotContain(token);
        assertThat(jdbc.sql("SELECT count(*) FROM sessions WHERE token_hash = ?").param(token).query(Long.class).single()).isZero();
        String room = jdbc.sql("SELECT rooms::text FROM rooms WHERE code = ?").param(created.body().path("code").stringValue()).query(String.class).single();
        assertThat(room).doesNotContain("owl-42", created.body().path("recoveryKey").stringValue());
    }

    // ---- Joining ----

    @Test
    void joiningIsCheckedByTheServer() {
        Game game = new Game(Map.of("passcode", "owl-42", "capacity", 2));
        String path = "/rooms/" + game.code + "/participants";
        Browser asha = browser();
        assertThat(asha.join(game.code, "Asha").code()).isEqualTo("BAD_PASSCODE");
        assertThat(asha.post(path, Map.of("name", "Asha", "passcode", "owl-42")).status()).isEqualTo(204);
        assertThat(asha.post(path, Map.of("name", "Asha 2", "passcode", "owl-42")).status()).as("same browser, same player").isEqualTo(204);
        assertThat(game.count("participants")).isEqualTo(1);
        assertThat(browser().post(path, Map.of("name", " ASHA ", "passcode", "owl-42")).code()).isEqualTo("NAME_TAKEN");
        assertThat(browser().post(path, Map.of("name", "B", "passcode", "owl-42")).code()).isEqualTo("NAME_INVALID");
        ok(game.host.send("entries.lock", null, Map.of("locked", true)));
        assertThat(browser().post(path, Map.of("name", "Bilal", "passcode", "owl-42")).code()).isEqualTo("REGISTRATION_CLOSED");
        ok(game.host.send("entries.lock", null, Map.of("locked", false)));
        assertThat(browser().post(path, Map.of("name", "Bilal", "passcode", "owl-42")).status()).isEqualTo(204);
        assertThat(browser().post(path, Map.of("name", "Chen", "passcode", "owl-42")).code()).isEqualTo("ROOM_FULL");
    }

    @Test
    void approvalCannotBeSkipped() {
        Game game = new Game(Map.of("requireApproval", true, "lateJoin", false));
        Live asha = game.playing("Asha"), bilal = game.playing("Bilal");
        ok(game.host.send("participant.status", null, Map.of("ids", List.of(asha.first().at("/me/id").stringValue()), "status", "active")));
        game.start();
        assertThat(browser().join(game.code, "Late").code()).isEqualTo("REGISTRATION_CLOSED");
        String attempt = game.arm();
        assertThat(bilal.send("ready", null, Map.of("ready", true)).code()).isEqualTo("NOT_ELIGIBLE");
        assertThat(buzz(bilal, attempt).code()).isEqualTo("NOT_ELIGIBLE");
        var accepted = buzz(asha, attempt);
        ok(accepted);
        // Wait for the same committed revision as the winner without asking the
        // pending projection to reveal that the room is currently answering.
        var waiting = bilal.untilVersion(accepted.roomVersion());
        assertThat(waiting.at("/game/phase").stringValue()).isEqualTo("lobby");
        assertThat(waiting.at("/game/timer").isNull()).isTrue();
        assertThat(waiting.at("/game/round/buzz").isNull()).isTrue();
        assertThat(waiting.at("/game/standings").isNull()).isTrue();
    }

    @Test
    void removalIsFinal() {
        Game game = new Game();
        Browser ashaBrowser = game.player("Asha");
        Live asha = ashaBrowser.live(game.code, "participant");
        game.player("Bilal");
        game.start();
        List<String> ids = List.of(asha.first().at("/me/id").stringValue());
        ok(game.host.send("participant.status", null, Map.of("ids", ids, "status", "removed")));
        assertThat(game.host.send("participant.status", null, Map.of("ids", ids, "status", "active")).accepted()).isFalse();
        assertThat(buzz(asha, game.arm()).code()).isEqualTo("NOT_ELIGIBLE");
        assertThat(ashaBrowser.join(game.code, "Asha again").code()).isEqualTo("REMOVED");
    }

    // ---- What is sent ----

    @Test
    void hiddenScoresNeverLeaveTheServer() {
        Game game = new Game(Map.of("leaderboard", "hidden"));
        Browser ashaBrowser = game.player("Asha");
        List<Live> audience = List.of(ashaBrowser.live(game.code, "participant"), browser().live(game.code, "display"), browser().live(game.code, "spectator"));
        game.start();
        String attempt = game.arm();
        ok(buzz(audience.getFirst(), attempt));
        // An unusual number, so finding it anywhere in the traffic means a leak.
        ok(game.host.send("judge", attempt, Map.of("result", "correct", "points", 7351)));
        for (Live client : audience) {
            client.untilPhase("resolved");
            assertThat(client.everythingReceived()).doesNotContain("7351", "\"score\"");
        }
        for (String text : List.of(ashaBrowser.get("/rooms/" + game.code + "/snapshot?role=participant").text(),
                browser().get("/rooms/" + game.code + "/snapshot?role=display").text()))
            assertThat(text).contains("\"standings\":null").doesNotContain("7351");
        assertThat(game.host.untilPhase("resolved").at("/game/standings/0/score").intValue()).isEqualTo(7351);
    }

    @Test
    void scoresBetweenRoundsAreWithheldWhileAQuestionIsOpen() {
        Game game = new Game(Map.of("leaderboard", "between-rounds"));
        Live asha = game.playing("Asha");
        game.start();
        assertThat(asha.untilPhase("ready").at("/game/standings").isArray()).isTrue();
        game.arm();
        assertThat(asha.untilPhase("armed").at("/game/standings").isNull()).isTrue();
    }

    @Test
    void spectatorsOffAlsoClosesTheBigScreenToStrangers() {
        Game game = new Game(Map.of("spectators", false));
        assertThat(browser().live(game.code, "spectator").closeCode()).isEqualTo(4403);
        assertThat(browser().live(game.code, "display").closeCode()).isEqualTo(4403);
        game.hostBrowser.live(game.code, "display").first();
    }

    // ---- Bad input ----

    @Test
    void nonsenseIsAnsweredNotObeyed() throws Exception {
        Game game = new Game();
        game.host.sendText("not json");
        assertThat(game.host.problem()).isEqualTo("MALFORMED");
        assertThat(game.host.send("round.arm").code()).as("missing field").isEqualTo("INVALID");
        assertThat(game.host.send("display.set", null, Map.of("announcement", "a\0b")).code()).isEqualTo("INVALID");
        assertThat(browser().post("/rooms", settings(Map.of("capacity", 100000))).status()).isEqualTo(400);
        assertThat(browser().post("/rooms", "{").code()).isEqualTo("INVALID");
        assertThat(browser().get("/nothing").status()).isEqualTo(404);
    }

    @Test
    void aFloodOfCommandsIsCutOff() {
        Game game = new Game();
        Live asha = game.playing("Asha");
        String last = "";
        for (int i = 0; i < 45; i++) last = asha.send("buzz").code();
        assertThat(last).isEqualTo("RATE_LIMITED");
    }
}
