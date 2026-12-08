package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;

/** Running the service, as opposed to a competition. */
class AdminTest extends ServerTest {

    @AfterEach
    void defaults() {
        jdbc.sql("DELETE FROM platform_settings").update();
        jdbc.sql("INSERT INTO platform_settings DEFAULT VALUES").update();
    }

    private static Map<String, Object> with(Browser admin, Map<String, ?> changes) {
        Map<String, Object> values = Browser.map(admin.get("/admin/settings").body());
        values.putAll(changes);
        return values;
    }

    private static void set(Browser admin, Map<String, ?> changes) {
        assertThat(admin.put("/admin/settings", with(admin, changes)).status()).isEqualTo(200);
    }

    // ---- Getting in ----

    @Test
    void theSetupCodeMakesOneAdministratorAndThenNothing() {
        jdbc.sql("UPDATE accounts SET admin = false").update();
        Map<String, Object> body = Map.of("email", email(), "name", "First", "password", PASSWORD, "code", SETUP_CODE);
        assertThat(browser().post("/account/admin-setup", with(body, "code", "not-the-code-but-long-enough")).code()).isEqualTo("BAD_CODE");
        assertThat(browser().post("/account/admin-setup", with(body, "code", "")).code()).isEqualTo("BAD_CODE");
        assertThat(browser().post("/account/admin-setup", body).status()).isEqualTo(204);
        assertThat(browser().post("/account/admin-setup", with(body, "email", email())).code()).isEqualTo("BAD_CODE");
    }

    private static Map<String, Object> with(Map<String, Object> map, String key, Object value) {
        Map<String, Object> copy = new java.util.HashMap<>(map);
        copy.put(key, value);
        return copy;
    }

    @Test
    void everyoneElseIsKeptOutAndTheRightEndsByItself() {
        Browser admin = admin(), organiser = organiser("Priya");
        Game game = new Game();
        for (String path : List.of("/admin/overview", "/admin/rooms", "/admin/settings", "/admin/audit", "/admin/limits", "/admin/rooms/" + game.code + "/names")) {
            assertThat(game.hostBrowser.get(path).code()).as(path).isEqualTo("SIGNED_OUT");
            assertThat(organiser.get(path).code()).as(path).isEqualTo("NOT_FOUND");
            assertThat(admin.get(path).status()).as(path).isEqualTo(200);
        }
        assertThat(organiser.post("/account/admin-session", Map.of("password", PASSWORD)).code()).isEqualTo("NOT_FOUND");
        assertThat(organiser.post("/admin/rooms/" + game.code + "/suspension", Map.of("suspended", true, "reason", "x")).status()).isEqualTo(404);
        assertThat(organiser.put("/admin/settings", with(admin, Map.of("maintenance", true))).status()).isEqualTo(404);
        assertThat(organiser.post("/admin/invitations", "{}").status()).isEqualTo(404);
        // Looking up who was in a room leaves a trace.
        assertThat(admin.get("/admin/audit").text()).contains("room.names_viewed");
        // An administrator is not a host.
        assertThat(admin.get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(401);
        assertThat(admin.get("/rooms/" + game.code + "/report").status()).isEqualTo(401);

        clock.advance(Duration.ofMinutes(61));
        assertThat(admin.get("/admin/rooms").code()).isEqualTo("CONFIRM_PASSWORD");
        String old = admin.cookies.get("ll_account");
        assertThat(admin.post("/account/admin-session", Map.of("password", PASSWORD)).status()).isEqualTo(204);
        assertThat(admin.cookies.get("ll_account")).isNotEqualTo(old);
        jdbc.sql("UPDATE accounts SET admin = false WHERE email = ?").param(emailOf(admin)).update();
        assertThat(admin.get("/admin/rooms").code()).isEqualTo("NOT_FOUND");
    }

    // ---- Rooms ----

    @Test
    void suspendingFreezesARoomAndRestoringContinuesIt() {
        Browser admin = admin();
        Game game = new Game(Map.of("questionSeconds", 60));
        Live asha = game.playing("Asha");
        game.start();
        String attempt = game.arm();
        clock.advance(Duration.ofSeconds(20));
        String path = "/admin/rooms/" + game.code + "/suspension";
        assertThat(admin.post(path, Map.of("suspended", true, "reason", " ")).status()).isEqualTo(400);
        assertThat(admin.post(path, Map.of("suspended", true, "reason", "Reported name")).status()).isEqualTo(204);
        assertThat(admin.post(path, Map.of("suspended", true, "reason", "Again")).code()).isEqualTo("ALREADY_DONE");

        game.host.until(s -> s.at("/game/status").asString("").equals("suspended"));
        assertThat(buzz(asha, attempt).code()).isEqualTo("SUSPENDED");
        assertThat(game.host.send("event.finish").code()).isEqualTo("SUSPENDED");
        assertThat(browser().join(game.code, "Late").code()).isEqualTo("SUSPENDED");
        assertThat(admin.get("/admin/rooms?state=suspended&q=" + game.code).body().path("total").intValue()).isEqualTo(1);

        clock.advance(Duration.ofMinutes(10));
        assertThat(admin.post(path, Map.of("suspended", false, "reason", "Resolved")).status()).isEqualTo(204);
        // The question timer stood still, so the buzzer is still open.
        ok(buzz(asha, attempt));
        var audit = admin.get("/admin/audit").body();
        assertThat(audit.at("/0/action").stringValue()).isEqualTo("room.restored");
        assertThat(audit.at("/1/detail").stringValue()).isEqualTo("Reported name");
    }

    // ---- Settings ----

    @Test
    void eachSettingChangesWhatTheServerDoes() {
        Browser admin = admin(), organiser = organiser("Priya");
        Game running = new Game();
        running.playing("Asha");

        set(admin, Map.of("maxCapacity", 50));
        assertThat(browser().post("/rooms", settings(Map.of("capacity", 51))).code()).isEqualTo("INVALID");
        assertThat(browser().post("/rooms", settings(Map.of("capacity", 50))).status()).isEqualTo(201);

        set(admin, Map.of("guestRooms", false));
        assertThat(browser().post("/rooms", settings(Map.of("capacity", 50))).code()).isEqualTo("GUESTS_OFF");
        assertThat(organiser.post("/rooms", settings(Map.of("capacity", 50))).status()).isEqualTo(201);

        set(admin, Map.of("spectators", false));
        assertThat(browser().live(running.code, "spectator").closeCode()).isEqualTo(4403);
        browser().live(running.code, "display").first();

        set(admin, Map.of("maxActiveRooms", 1));
        assertThat(organiser.post("/rooms", settings(Map.of("capacity", 50))).code()).isEqualTo("RATE_LIMITED");

        set(admin, Map.of("maintenance", true));
        assertThat(organiser.post("/rooms", settings(Map.of("capacity", 50))).code()).isEqualTo("MAINTENANCE");
        // A running event, created under the old limits, plays on.
        running.playing("Bilal");
        running.start();
        running.arm();

        assertThat(admin.put("/admin/settings", with(admin, Map.of("maxCapacity", 501))).status()).isEqualTo(400);
        assertThat(admin.put("/admin/settings", with(admin, Map.of("registration", "anyone"))).status()).isEqualTo(400);
        assertThat(admin.get("/admin/audit").body().at("/0/action").stringValue()).isEqualTo("settings.changed");
    }

    @Test
    void retentionIsFixedWhenARoomIsCreated() {
        Browser admin = admin();
        Game before = new Game();
        set(admin, Map.of("guestRetentionDays", 1));
        Game after = new Game();
        assertThat(jdbc.sql("SELECT retention_days FROM rooms WHERE code IN (?, ?) ORDER BY created_at").param(before.code).param(after.code)
                .query(Integer.class).list()).containsExactly(30, 1);
        ok(after.host.send("entries.lock", null, Map.of("locked", true)));
        assertThat(jdbc.sql("SELECT expires_at - active_at = interval '1 day' FROM rooms WHERE code = ?").param(after.code).query(Boolean.class).single()).isTrue();
    }

    // ---- Accounts ----

    @Test
    void invitationsAndResetsWorkOnceAndDisablingTakesEffectAtOnce() {
        Browser admin = admin();
        set(admin, Map.of("registration", "invite"));
        Map<String, Object> body = Map.of("email", email(), "name", "Invited", "password", PASSWORD);
        assertThat(browser().post("/account", body).code()).isEqualTo("BAD_CODE");
        String code = admin.post("/admin/invitations", "{}").body().path("code").stringValue();
        Browser invited = browser();
        // A failed registration does not use the invitation up.
        assertThat(invited.post("/account", with(with(body, "code", code), "email", emailOf(admin))).code()).isEqualTo("EMAIL_TAKEN");
        assertThat(invited.post("/account", with(body, "code", code)).status()).isEqualTo(204);
        assertThat(browser().post("/account", with(with(body, "code", code), "email", email())).code()).isEqualTo("BAD_CODE");
        Game game = new Game(invited, Map.of());

        String reset = admin.post("/admin/password-resets", Map.of("email", emailOf(invited))).body().path("code").stringValue();
        // A reset code cannot register anyone, and works once.
        assertThat(browser().post("/account", with(with(body, "code", reset), "email", email())).code()).isEqualTo("BAD_CODE");
        Browser back = browser();
        assertThat(back.post("/account/password-reset", Map.of("code", reset, "password", "a brand new one")).status()).isEqualTo(204);
        assertThat(game.host.closeCode()).isEqualTo(4401);
        assertThat(browser().post("/account/password-reset", Map.of("code", reset, "password", "a brand new one")).code()).isEqualTo("BAD_CODE");

        Map<String, Object> disable = Map.of("email", emailOf(back), "disabled", true);
        assertThat(admin.post("/admin/account-state", disable).status()).isEqualTo(204);
        assertThat(back.get("/account/rooms").code()).isEqualTo("SIGNED_OUT");
        assertThat(browser().post("/account/sign-in", Map.of("email", body.get("email"), "password", "a brand new one")).code()).isEqualTo("BAD_LOGIN");

        set(admin, Map.of("registration", "closed"));
        assertThat(browser().post("/account", body).code()).isEqualTo("ACCOUNTS_CLOSED");
        String log = admin.get("/admin/audit").text();
        assertThat(log).contains("account.disabled", "account.password_reset").doesNotContain(code, reset, PASSWORD, "brand new");
    }
}
