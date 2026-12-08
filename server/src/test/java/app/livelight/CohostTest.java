package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.Live.Ack;
import app.livelight.support.ServerTest;

/** People the host has asked to help, and what stops them doing more than that. */
class CohostTest extends ServerTest {

    private static final List<String> SCOREKEEPER = List.of("adjudicate", "award", "correct", "history");

    @Autowired
    private TransactionTemplate transaction;

    private static Browser.Response invite(Game game, String name, List<String> permissions) {
        return game.hostBrowser.post("/rooms/" + game.code + "/cohosts", Map.of("name", name, "role", "custom", "permissions", permissions));
    }

    private static Browser.Response accept(Browser b, String code, String token) {
        return b.post("/rooms/" + code + "/cohost-sessions", Map.of("token", token));
    }

    private Browser helper(Game game, String name, List<String> permissions) {
        Browser b = browser();
        assertThat(accept(b, game.code, invite(game, name, permissions).body().path("token").stringValue()).status()).isEqualTo(204);
        return b;
    }

    private static String idOf(Game game, String name) {
        for (var c : game.host.until(s -> s.path("cohosts").toString().contains(name)).path("cohosts"))
            if (c.path("name").stringValue().equals(name)) return c.path("id").stringValue();
        throw new AssertionError(name);
    }

    // ---- Invitations ----

    @Test
    void anInvitationWorksOnceForOnePersonInOneRoom() throws Exception {
        Game game = new Game(), other = new Game();
        String token = invite(game, "Meera", SCOREKEEPER).body().path("token").stringValue();
        assertThat(jdbc.sql("SELECT invite_hash FROM cohosts c JOIN rooms r ON r.id = c.room_id WHERE r.code = ?").param(game.code)
                .query(String.class).single()).isNotEqualTo(token);
        assertThat(accept(browser(), other.code, token).code()).isEqualTo("BAD_INVITATION");

        Browser one = browser(), two = browser();
        var first = CompletableFuture.supplyAsync(() -> accept(one, game.code, token).status());
        var second = CompletableFuture.supplyAsync(() -> accept(two, game.code, token).status());
        assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(204, 403);
        assertThat(game.count("sessions")).isEqualTo(2);
        assertThat(game.host.everythingReceived()).doesNotContain(token);
    }

    @Test
    void oldWithdrawnAndReplacedInvitationsAreDead() {
        Game game = new Game();
        String expired = invite(game, "Meera", SCOREKEEPER).body().path("token").stringValue();
        clock.advance(Duration.ofHours(25));
        assertThat(accept(browser(), game.code, expired).code()).isEqualTo("BAD_INVITATION");

        String path = "/rooms/" + game.code + "/cohosts/" + idOf(game, "Meera");
        String fresh = game.hostBrowser.post(path + "/invitation", "{}").body().path("token").stringValue();
        Browser meera = browser();
        assertThat(accept(meera, game.code, fresh).status()).isEqualTo(204);
        // Asking again signs the first device out.
        Live desk = meera.live(game.code, "cohost");
        desk.first();
        String newer = game.hostBrowser.post(path + "/invitation", "{}").body().path("token").stringValue();
        assertThat(desk.closeCode()).isEqualTo(4401);

        assertThat(game.hostBrowser.delete(path).status()).isEqualTo(204);
        assertThat(accept(browser(), game.code, newer).code()).isEqualTo("BAD_INVITATION");
    }

    // ---- Permissions ----

    @Test
    void eachCommandNeedsItsOwnPermission() {
        Game game = new Game();
        game.playing("Asha");
        game.start();
        Live assistant = helper(game, "Arun", List.of("participants", "teams", "display")).live(game.code, "cohost");
        Live scorer = helper(game, "Meera", List.of("award")).live(game.code, "cohost");
        String asha = game.host.first().at("/people/0/id").stringValue();

        ok(assistant.send("entries.lock", null, Map.of("locked", true)));
        ok(assistant.send("display.set", null, Map.of("announcement", "Welcome")));
        for (Ack ack : List.of(assistant.send("round.arm", null, Map.of("practice", false)), assistant.send("score.undo", null, Map.of("entryId", asha)),
                assistant.send("stage.complete", null, Map.of("stageId", asha)), scorer.send("entries.lock", null, Map.of("locked", false))))
            assertThat(ack.code()).isEqualTo("FORBIDDEN");
        // Finishing belongs to the host whatever the permissions.
        assertThat(assistant.send("event.finish").code()).isEqualTo("UNAUTHORIZED");

        ok(scorer.send("score.adjust", null, Map.of("participantId", asha, "delta", 5, "action", "bonus", "note", "")));
        assertThat(scorer.send("score.adjust", null, Map.of("participantId", asha, "delta", 5, "action", "correction", "note", "")).code()).isEqualTo("FORBIDDEN");
        assertThat(scorer.send("score.adjust", null, Map.of("participantId", asha, "delta", 5, "action", " correction", "note", "")).code()).isEqualTo("FORBIDDEN");
        assertThat(game.host.until(s -> s.path("scores").size() == 1).at("/scores/0/by").stringValue()).isEqualTo("Meera");
    }

    @Test
    void onlyTheHostManagesTheCrewAndTheRoom() {
        Game game = new Game(), other = new Game();
        Browser meera = helper(game, "Meera", List.of("rounds", "adjudicate", "award", "correct", "participants", "teams", "display", "history", "settings"));
        String room = "/rooms/" + game.code, self = room + "/cohosts/" + idOf(game, "Meera");
        assertThat(meera.post(room + "/cohosts", Map.of("name", "Friend", "role", "custom", "permissions", List.of("rounds"))).status()).isEqualTo(401);
        assertThat(meera.put(self, Map.of("role", "custom", "permissions", List.of("rounds"))).status()).isEqualTo(401);
        assertThat(meera.post(room + "/recovery-key", "{}").status()).isEqualTo(401);
        assertThat(meera.get(room + "/snapshot?role=host").status()).isEqualTo(401);
        assertThat(meera.get("/admin/rooms").status()).isEqualTo(401);
        assertThat(meera.get(room + "/report").status()).isEqualTo(200);

        // Her cookie means nothing in another room, even renamed to fit.
        meera.cookies.put("ll_crew_" + other.code, meera.cookies.get("ll_crew_" + game.code));
        assertThat(meera.live(other.code, "cohost").closeCode()).isEqualTo(4401);
        assertThat(other.hostBrowser.delete("/rooms/" + other.code + "/cohosts/" + idOf(game, "Meera")).status()).isEqualTo(404);
    }

    @Test
    void aCohostIsSentOnlyWhatTheirPermissionsNeed() {
        Game game = new Game(Map.of("leaderboard", "hidden"));
        Live asha = game.playing("Asha");
        game.start();
        Browser arunBrowser = helper(game, "Arun", List.of("participants", "display"));
        Live arun = arunBrowser.live(game.code, "cohost"), meera = helper(game, "Meera", SCOREKEEPER).live(game.code, "cohost");
        String attempt = game.arm();
        ok(buzz(asha, attempt));
        ok(game.judge(attempt, "correct"));

        var plain = arun.untilPhase("resolved");
        assertThat(plain.at("/game/standings").isNull()).isTrue();
        assertThat(plain.at("/game/round/buzz/points").isNull()).isTrue();
        assertThat(plain.path("scores").size() + plain.path("log").size() + plain.path("cohosts").size() + plain.path("stageBoards").size()).isZero();
        assertThat(meera.untilPhase("resolved").at("/game/standings/0/score").intValue()).isEqualTo(10);
        assertThat(arunBrowser.get("/rooms/" + game.code + "/report").code()).isEqualTo("FORBIDDEN");
        assertThat(arunBrowser.get("/rooms/" + game.code + "/export/scores.csv").code()).isEqualTo("FORBIDDEN");
    }

    // ---- Changes while connected ----

    @Test
    void newPermissionsApplyToAnOpenConnection() {
        Game game = new Game();
        game.playing("Asha");
        game.start();
        Live meera = helper(game, "Meera", List.of("rounds")).live(game.code, "cohost");
        ok(meera.send("event.pause", null, Map.of("paused", true)));
        assertThat(game.hostBrowser.put("/rooms/" + game.code + "/cohosts/" + idOf(game, "Meera"),
                Map.of("role", "custom", "permissions", List.of("display"))).status()).isEqualTo(204);
        assertThat(meera.send("event.pause", null, Map.of("paused", false)).code()).isEqualTo("FORBIDDEN");
        assertThat(meera.until(s -> s.at("/you/permissions").size() == 1 && s.at("/you/permissions/0").asString("").equals("display"))).isNotNull();
    }

    @Test
    void aRevokedCohostIsCutOffAndSentNothingMore() {
        Game game = new Game();
        Browser browser = helper(game, "Meera", SCOREKEEPER);
        Live meera = browser.live(game.code, "cohost");
        meera.first();
        assertThat(game.hostBrowser.delete("/rooms/" + game.code + "/cohosts/" + idOf(game, "Meera")).status()).isEqualTo(204);
        assertThat(meera.closeCode()).isEqualTo(4401);
        game.playing("Arrived later");
        game.host.until(s -> s.path("people").size() == 1);
        assertThat(meera.everythingReceived()).doesNotContain("Arrived later");
        assertThat(browser.live(game.code, "cohost").closeCode()).isEqualTo(4401);
        assertThat(browser.get("/rooms/" + game.code + "/report").status()).isEqualTo(401);
    }

    /** The command waits for the room while the revocation commits, so it must be refused when its turn comes. */
    @Test
    void revokingWinsOverACommandAlreadyInTheQueue() {
        Game game = new Game();
        Live meera = helper(game, "Meera", List.of("participants")).live(game.code, "cohost");
        meera.first();
        CompletableFuture<Ack> command = transaction.execute(tx -> {
            jdbc.sql("SELECT 1 FROM rooms WHERE code = ? FOR UPDATE").param(game.code).query(Integer.class).single();
            jdbc.sql("UPDATE cohosts SET revoked_at = now() WHERE name = 'Meera' AND room_id = (SELECT id FROM rooms WHERE code = ?)").param(game.code).update();
            var sent = meera.sendAsync(UUID.randomUUID(), "entries.lock", null, Map.of("locked", true));
            while (jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Long.class).single() == 0) Thread.onSpinWait();
            return sent;
        });
        assertThat(command.join().code()).isEqualTo("UNAUTHORIZED");
        assertThat(jdbc.sql("SELECT locked FROM rooms WHERE code = ?").param(game.code).query(Boolean.class).single()).isFalse();
    }

    @Test
    void twoOrganisersScoringOneAnswerScoreItOnce() {
        Game game = new Game();
        Live asha = game.playing("Asha"), meera = helper(game, "Meera", SCOREKEEPER).live(game.code, "cohost");
        game.start();
        for (int round = 1; round <= 5; round++) {
            String attempt = game.arm();
            ok(buzz(asha, attempt));
            var host = game.host.sendAsync(UUID.randomUUID(), "judge", attempt, Map.of("result", "correct"));
            var cohost = meera.sendAsync(UUID.randomUUID(), "judge", attempt, Map.of("result", "incorrect"));
            assertThat(List.of(host.join().accepted(), cohost.join().accepted())).containsExactlyInAnyOrder(true, false);
            assertThat(List.of(host.join().code(), cohost.join().code())).containsExactlyInAnyOrder("", "ALREADY_DONE");
            assertThat(game.count("score_entries")).isEqualTo(round);
            game.next(attempt);
        }
        // A scorekeeper acting on an earlier question after the host has moved on changes nothing.
        assertThat(meera.send("judge", game.arm(), Map.of("result", "correct")).code()).isEqualTo("NOT_ALLOWED_NOW");
        assertThat(meera.everythingReceived()).doesNotContain("token");
    }
}
