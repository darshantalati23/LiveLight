package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.Environment;

import app.livelight.session.AttemptLimiter;
import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;

/** Organiser accounts, the rooms they own and the templates they save. */
class AccountTest extends ServerTest {

    @Autowired
    private AttemptLimiter limiter;

    private static Browser.Response signIn(Browser b, String email, String password) {
        return b.post("/account/sign-in", Map.of("email", email, "password", password));
    }

    // ---- Signing in ----

    @Test
    void anAccountWorksFromAnyBrowserAndLeavesNoSecretBehind() {
        Browser laptop = organiser("Priya");
        String email = emailOf(laptop);
        Browser phone = browser();
        Browser.Response signedIn = signIn(phone, "  " + email.toUpperCase() + " ", PASSWORD);
        assertThat(signedIn.status()).isEqualTo(204);
        assertThat(signedIn.setCookie()).contains("HttpOnly", "SameSite=Strict", "Path=/api");
        assertThat(phone.get("/account").body().at("/me/name").stringValue()).isEqualTo("Priya");

        assertThat(browser().post("/account", Map.of("email", email, "name", "Copy", "password", PASSWORD)).code()).isEqualTo("EMAIL_TAKEN");
        assertThat(jdbc.sql("SELECT password_hash FROM accounts WHERE email = ?").param(email).query(String.class).single()).startsWith("$2");
        assertThat(jdbc.sql("SELECT count(*) FROM account_sessions WHERE token_hash = ?").param(phone.cookies.get("ll_account")).query(Long.class).single()).isZero();
    }

    @Test
    void wrongPasswordsLookLikeUnknownAccountsAndAreLimited() throws Exception {
        String email = emailOf(organiser("Priya"));
        Browser guesser = browser();
        assertThat(signIn(guesser, email, "not the password").text()).isEqualTo(signIn(guesser, email(), "not the password").text());
        Browser.Response last = null;
        // Counted per minute: stopped, the clock cannot split the guesses over two.
        try (var sameMinute = clock.freeze()) {
            for (int i = 0; i < 11; i++) last = signIn(guesser, email, "guess number " + i);
        }
        assertThat(last.status()).isEqualTo(429);
        // The owner, somewhere else, is not locked out.
        assertThat(signIn(browser(), email, PASSWORD).status()).isEqualTo(204);
    }

    @Test
    void weakOrOverlongPasswordsAndBadAddressesAreRefused() {
        for (String password : List.of("short", "x".repeat(73), "é".repeat(40)))
            assertThat(browser().post("/account", Map.of("email", email(), "name", "A", "password", password)).code()).isEqualTo("INVALID");
        assertThat(browser().post("/account", Map.of("email", "nobody", "name", "A", "password", PASSWORD)).code()).isEqualTo("INVALID");
        // Nobody can promote themselves by adding a field.
        assertThat(browser().post("/account", Map.of("email", email(), "name", "A", "password", PASSWORD, "admin", true)).status()).isEqualTo(400);
    }

    @Test
    void signingInNeverKeepsAnEarlierToken() {
        Browser b = organiser("Priya");
        String planted = b.cookies.get("ll_account");
        assertThat(signIn(b, emailOf(b), PASSWORD).status()).isEqualTo(204);
        assertThat(b.cookies.get("ll_account")).isNotEqualTo(planted);
        b.cookies.put("ll_account", planted);
        assertThat(b.get("/account").body().path("me").isNull()).isTrue();
    }

    @Test
    void aSignInExpires() {
        Browser b = organiser("Priya");
        Game game = new Game(b, Map.of());
        clock.advance(Duration.ofDays(15));
        assertThat(b.get("/account/rooms").code()).isEqualTo("SIGNED_OUT");
        // The room session it opened cannot outlive it.
        assertThat(b.get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(401);
    }

    @Test
    void signingOutOrChangingThePasswordEndsTheRoomsItOpened() {
        Browser b = organiser("Priya");
        String email = emailOf(b);
        Game first = new Game(b, Map.of());
        assertThat(b.post("/account/sign-out", "{}").status()).isEqualTo(204);
        assertThat(first.host.closeCode()).isEqualTo(4401);

        Browser one = browser(), two = browser();
        signIn(one, email, PASSWORD);
        signIn(two, email, PASSWORD);
        Game second = new Game(one, Map.of());
        assertThat(two.post("/account/password", Map.of("current", "wrong password", "password", "another long one")).code()).isEqualTo("BAD_LOGIN");
        assertThat(two.post("/account/password", Map.of("current", PASSWORD, "password", "another long one")).status()).isEqualTo(204);
        assertThat(second.host.closeCode()).isEqualTo(4401);
        assertThat(one.get("/account/rooms").code()).isEqualTo("SIGNED_OUT");
        assertThat(two.get("/account/rooms").status()).isEqualTo(200);
        assertThat(signIn(browser(), email, PASSWORD).code()).isEqualTo("BAD_LOGIN");
    }

    // ---- Owning rooms ----

    @Test
    void anOwnerOpensTheirRoomAnywhereEvenAfterARestart() {
        Browser laptop = organiser("Priya");
        Game game = new Game(laptop, Map.of("name", "Owned quiz"));
        Browser tablet = browser();
        signIn(tablet, emailOf(laptop), PASSWORD);
        assertThat(tablet.get("/account/rooms?q=owned&status=lobby").body().path("total").intValue()).isEqualTo(1);
        try (var restarted = new SpringApplicationBuilder(LiveLightApplication.class).run("--server.port=0", "--spring.data.redis.url=" + REDIS,
                "--spring.datasource.url=" + DB.url(), "--spring.datasource.username=" + DB.user(), "--spring.datasource.password=" + DB.password())) {
            Browser again = tablet.movedTo(restarted.getBean(Environment.class).getRequiredProperty("local.server.port", Integer.class));
            assertThat(again.post("/account/rooms/" + game.code + "/host-session", "{}").status()).isEqualTo(204);
            assertThat(again.live(game.code, "host").first().path("owned").booleanValue()).isTrue();
        }
        // The laptop is the same owner, so it was not signed out.
        assertThat(laptop.get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(200);
    }

    @Test
    void aStrangersAccountReachesNothing() {
        Browser owner = organiser("Priya"), stranger = organiser("Sam");
        Game game = new Game(owner, Map.of());
        String room = "/rooms/" + game.code;
        assertThat(stranger.post("/account" + room + "/host-session", "{}").status()).isEqualTo(404);
        assertThat(stranger.delete("/account" + room).status()).isEqualTo(404);
        assertThat(stranger.post(room + "/owner", "{}").status()).isEqualTo(401);
        for (String path : List.of("/report", "/timeline", "/timeline/1", "/export/scores.csv", "/export/history.json", "/setup", "/snapshot?role=host"))
            assertThat(stranger.get(room + path).status()).as(path).isEqualTo(401);
        assertThat(stranger.get("/account/rooms").body().path("total").intValue()).isZero();
        // Percent signs are text, not "match anything".
        assertThat(owner.get("/account/rooms?q=%25").body().path("total").intValue()).isZero();
    }

    @Test
    void claimingNeedsTheHostSessionAndTheAccountAndHappensOnce() {
        Game game = new Game();
        Browser priya = organiser("Priya");
        String claim = "/rooms/" + game.code + "/owner";
        assertThat(game.hostBrowser.post(claim, "{}").code()).isEqualTo("SIGNED_OUT");
        assertThat(priya.post(claim, "{}").code()).isEqualTo("UNAUTHORIZED");

        game.hostBrowser.cookies.put("ll_account", priya.cookies.get("ll_account"));
        assertThat(game.hostBrowser.post(claim, "{}").status()).isEqualTo(204);
        assertThat(game.hostBrowser.post(claim, "{}").code()).isEqualTo("ALREADY_DONE");
        ok(game.host.send("entries.lock", null, Map.of("locked", true)));
        assertThat(priya.get("/account/rooms").body().at("/rooms/0/code").stringValue()).isEqualTo(game.code);

        Browser sam = organiser("Sam");
        sam.cookies.put("ll_host_" + game.code, game.hostBrowser.cookies.get("ll_host_" + game.code));
        assertThat(sam.post(claim, "{}").code()).isEqualTo("NOT_ALLOWED_NOW");
    }

    @Test
    void theAccountWinsBackARoomTakenWithTheRecoveryKey() {
        Browser owner = organiser("Priya");
        Game game = new Game(owner, Map.of());
        Browser thief = browser();
        assertThat(thief.post("/rooms/" + game.code + "/host-sessions", Map.of("recoveryKey", game.recoveryKey)).status()).isEqualTo(204);
        assertThat(game.host.closeCode()).isEqualTo(4401);
        Live stolen = thief.live(game.code, "host");
        stolen.first();
        assertThat(owner.post("/account/rooms/" + game.code + "/host-session", "{}").status()).isEqualTo(204);
        assertThat(stolen.closeCode()).isEqualTo(4401);
        owner.live(game.code, "host").first();
    }

    @Test
    void claimingAndRecoveringAtOnceLeaveOneConsistentHost() throws Exception {
        for (int i = 0; i < 5; i++) {
            Game game = new Game();
            Browser priya = organiser("Priya"), other = browser();
            game.hostBrowser.cookies.put("ll_account", priya.cookies.get("ll_account"));
            var claim = CompletableFuture.supplyAsync(() -> game.hostBrowser.post("/rooms/" + game.code + "/owner", "{}").status());
            var recover = CompletableFuture.supplyAsync(() -> other.post("/rooms/" + game.code + "/host-sessions", Map.of("recoveryKey", game.recoveryKey)).status());
            assertThat(recover.get()).isEqualTo(204);
            boolean owned = claim.get() == 204;
            assertThat(jdbc.sql("SELECT owner_id IS NOT NULL FROM rooms WHERE code = ?").param(game.code).query(Boolean.class).single()).isEqualTo(owned);
            // Whichever came second signed the other out. The account can still get in if it owns the room.
            assertThat(jdbc.sql("SELECT count(*) FROM sessions s JOIN rooms r ON r.id = s.room_id WHERE r.code = ? AND s.role = 'HOST' AND s.revoked_at IS NULL")
                    .param(game.code).query(Long.class).single()).isEqualTo(1);
            assertThat(priya.post("/account/rooms/" + game.code + "/host-session", "{}").status()).isEqualTo(owned ? 204 : 404);
        }
    }

    @Test
    void deletingAnEventOrAnAccountRemovesOnlyWhatBelongsToIt() {
        Browser owner = organiser("Priya");
        Game doomed = new Game(owner, Map.of()), kept = new Game(owner, Map.of()), guest = new Game();
        doomed.playing("Asha");
        doomed.start();
        assertThat(owner.delete("/account/rooms/" + doomed.code).code()).isEqualTo("NOT_ALLOWED_NOW");
        ok(doomed.host.send("event.finish"));
        assertThat(owner.delete("/account/rooms/" + doomed.code).status()).isEqualTo(204);
        assertThat(doomed.host.closeCode()).isEqualTo(4404);
        assertThat(owner.get("/account/rooms").body().path("total").intValue()).isEqualTo(1);

        assertThat(owner.post("/account/deletion", Map.of("password", "not my password")).code()).isEqualTo("BAD_LOGIN");
        // Deleting the account must not be a way round the rules for deleting one event.
        jdbc.sql("UPDATE rooms SET suspended = true WHERE code = ?").param(kept.code).update();
        assertThat(owner.post("/account/deletion", Map.of("password", PASSWORD)).code()).isEqualTo("NOT_ALLOWED_NOW");
        jdbc.sql("UPDATE rooms SET suspended = false, status = 'LIVE' WHERE code = ?").param(kept.code).update();
        assertThat(owner.post("/account/deletion", Map.of("password", PASSWORD)).code()).isEqualTo("NOT_ALLOWED_NOW");
        jdbc.sql("UPDATE rooms SET status = 'FINISHED' WHERE code = ?").param(kept.code).update();
        // Strangers who used up the tries for this email do not stop someone already signed in.
        for (int i = 0; i < 100; i++) limiter.begin("sign in to one account", emailOf(owner), 100);
        assertThat(owner.post("/account/deletion", Map.of("password", PASSWORD)).status()).isEqualTo(204);
        assertThat(browser().get("/rooms/" + kept.code).status()).isEqualTo(404);
        assertThat(browser().get("/rooms/" + guest.code).status()).isEqualTo(200);
    }

    // ---- Templates ----

    @Test
    void aTemplateOrCopyCarriesTheSetupAndNothingElse() {
        Browser owner = organiser("Priya");
        Map<String, Object> stage = Map.of("name", "Final", "mode", "ranked", "teamPolicy", "captain", "questions", 4,
                "scoring", Map.of("correct", 20, "incorrect", -10, "partial", 7), "captureMs", 900, "qualifyCount", 2);
        Game game = new Game(owner, Map.of("name", "League", "participation", "team", "teamNames", List.of("Reds", "Blues"),
                "stages", List.of(stage), "passcode", "tiger"));
        assertThat(game.hostBrowser.post("/rooms/" + game.code + "/participants", Map.of("name", "Asha", "passcode", "tiger")).status()).isEqualTo(204);

        var setup = owner.get("/rooms/" + game.code + "/setup");
        assertThat(setup.text()).doesNotContain("Asha", "tiger", "$2", game.code, game.recoveryKey);
        assertThat(setup.body().at("/stages/0/scoring/partial").intValue()).isEqualTo(7);
        assertThat(owner.post("/account/templates", Map.of("name", "League night", "config", setup.body())).status()).isEqualTo(201);
        var saved = owner.get("/account/templates").body().get(0);
        Game copy = new Game(owner, Browser.map(saved.path("config")));
        // A name the lobby accepts must also survive being copied.
        assertThat(owner.post("/rooms", settings(Map.of("participation", "team", "teamNames", List.of("🦊".repeat(24), "Blues")))).status()).isEqualTo(201);
        assertThat(copy.code).isNotEqualTo(game.code);
        assertThat(copy.count("participants")).isZero();
        assertThat(owner.get("/rooms/" + copy.code + "/setup").body()).isEqualTo(setup.body());

        String path = "/account/templates/" + saved.path("id").stringValue();
        Browser stranger = organiser("Sam");
        assertThat(stranger.put(path, Map.of("name", "Mine", "config", setup.body())).status()).isEqualTo(404);
        assertThat(stranger.delete(path).status()).isEqualTo(404);
        assertThat(owner.put(path, Map.of("name", "Renamed", "config", setup.body())).status()).isEqualTo(204);
        assertThat(owner.get("/account/templates").body().at("/0/name").stringValue()).isEqualTo("Renamed");
        assertThat(owner.delete(path).status()).isEqualTo(204);
        assertThat(owner.get("/account/templates").body().isEmpty()).isTrue();
    }
}
