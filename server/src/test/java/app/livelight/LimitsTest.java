package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import app.livelight.session.AttemptLimiter;
import app.livelight.shared.Rejection;
import app.livelight.support.Browser;
import app.livelight.support.Live;
import app.livelight.support.ServerTest;

/** What bounds the work strangers can cause, without stopping a real audience. */
class LimitsTest extends ServerTest {

    @Autowired
    private ApplicationContext context;
    @Autowired
    private AttemptLimiter limiter;
    @Autowired
    private org.springframework.data.redis.core.StringRedisTemplate redis;

    /** 120 phones behind one address look the room up, join and connect at the same moment. */
    @Test
    void aHallSharingOneAddressGetsIn() throws Exception {
        Game game = new Game(Map.of("capacity", 200, "passcode", "tiger"));
        String hall = browser().address;
        var together = new CyclicBarrier(120);
        try (var threads = Executors.newFixedThreadPool(120)) {
            List<Future<Integer>> joined = new ArrayList<>();
            for (int i = 0; i < 120; i++) {
                int n = i;
                joined.add(threads.submit(() -> {
                    Browser phone = browser();
                    phone.address = hall;
                    phone.get("/rooms/" + game.code);
                    together.await();
                    return phone.post("/rooms/" + game.code + "/participants", Map.of("name", "Player " + n, "passcode", "tiger")).status();
                }));
            }
            for (var status : joined) assertThat(status.get()).isEqualTo(204);
        }
        assertThat(game.count("participants")).isEqualTo(120);
    }

    @Test
    void tryingRandomCodesIsCutOffWithoutHidingRealRooms() throws Exception {
        Game game = new Game();
        Browser scanner = browser();
        Browser.Response last = null;
        // Counted per minute: stopped, the clock cannot split the tries over two.
        try (var sameMinute = clock.freeze()) {
            for (int i = 0; i < 301; i++) last = scanner.get("/rooms/00000");
        }
        assertThat(last.status()).isEqualTo(429);
        assertThat(browser().get("/rooms/" + game.code).status()).isEqualTo(200);
        assertThat(admin().get("/admin/limits").text()).contains("unknown room code").doesNotContain(scanner.address);
    }

    @Test
    void aRoomRefusesAFloodOfWrongPasscodesFromManyAddresses() throws Exception {
        Game game = new Game(Map.of("passcode", "tiger"));
        try (var sameMinute = clock.freeze()) {
            // 300 bcrypt comparisons would only slow the test down, so they are counted directly.
            for (int i = 0; i < 300; i++) limiter.begin("passcode, one room", game.code, 300);
            Browser.Response refused = browser().post("/rooms/" + game.code + "/participants", Map.of("name", "Asha", "passcode", "wrong"));
            assertThat(refused.status()).isEqualTo(429);
        }
    }

    @Test
    void countersCannotFillTheMemory() {
        Map<?, ?> counts = (Map<?, ?>) ReflectionTestUtils.getField(limiter, "counts");
        // The current minute: older ones are forgotten in the background.
        long minute = clock.millis() / 60_000;
        try {
            for (int i = 0; i < 110_000; i++) ReflectionTestUtils.invokeMethod(limiter, "beginLocally", minute, "flood", "address " + i, Integer.MAX_VALUE);
            assertThat(counts.size()).isLessThanOrEqualTo(100_100);
            // A full table must not switch the limits off for somebody new.
            // This is the count each replica keeps while Redis is unreachable.
            for (int i = 0; i < 10; i++) ReflectionTestUtils.invokeMethod(limiter, "beginLocally", minute, "guess", "newcomer " + i, 10);
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(limiter, "beginLocally", minute, "guess", "another newcomer", 10)).isInstanceOf(Rejection.class);
        } finally {
            counts.clear();
        }
    }

    @Test
    void onlyWrongPasscodesCountAgainstAnAddress() throws Exception {
        try (var sameMinute = clock.freeze()) {
            // 150 right passcodes typed at the same moment: none is refused, because none was wrong.
            List<AttemptLimiter.Mistakes> tries = new ArrayList<>();
            for (int i = 0; i < 150; i++) tries.add(limiter.mistakes("mistakes-check", "one hall", 100));
            // 100 wrong ones, and the next try is refused.
            for (int i = 0; i < 100; i++) tries.get(i).wrong();
            assertThatThrownBy(() -> limiter.mistakes("mistakes-check", "one hall", 100)).isInstanceOf(Rejection.class);
        }
    }

    @Test
    void aRefundAfterTheCountRanOutLeavesNothingBehind() {
        AttemptLimiter.Try attempt = limiter.begin("refund-check", "someone", 10);
        // The count's two minutes passed, or Redis restarted, before the try turned out to be legitimate.
        redis.delete(redis.keys("livelight:limit:*:refund-check:*"));
        attempt.succeeded();
        // A plain DECR would have left a count of -1 that never expires.
        assertThat(redis.keys("livelight:limit:*:refund-check:*")).isEmpty();
    }

    @Test
    void whileRedisIsAwayTheReplicasTogetherAllowNoMoreThanTheLimit() {
        assertThat((Integer) ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "share", 10, 3)).isEqualTo(3);
        assertThat((Integer) ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "share", 10, 1)).isEqualTo(10);
        assertThat((Integer) ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "share", 2, 3)).isEqualTo(1);
    }

    @Test
    void anIpv6NetworkCountsAsOneAddress() {
        assertThat((String) ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "network", "2001:db8:1:2::1"))
                .isEqualTo(ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "network", "2001:db8:1:2:ffff::9"))
                .isNotEqualTo(ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "network", "2001:db8:1:3::1"));
        assertThat((String) ReflectionTestUtils.invokeMethod(AttemptLimiter.class, "network", "203.0.113.9")).isEqualTo("203.0.113.9");
    }

    @Test
    void wrongPasscodesDoNotUseUpTheRoomsJoins() {
        Game game = new Game(Map.of("passcode", "tiger"));
        for (int i = 0; i < 599; i++) limiter.begin("join", game.code, 600);
        browser().post("/rooms/" + game.code + "/participants", Map.of("name", "Guess", "passcode", "wrong"));
        assertThat(browser().post("/rooms/" + game.code + "/participants", Map.of("name", "Asha", "passcode", "tiger")).status()).isEqualTo(204);
    }

    @Test
    void anAudienceCannotPushOutTheHostsBigScreen() {
        Game game = new Game();
        List<Live> crowd = new ArrayList<>();
        for (int i = 0; i < 300; i++) crowd.add(browser().live(game.code, "spectator"));
        crowd.getLast().first();
        assertThat(browser().live(game.code, "display").closeCode()).isEqualTo(4429);
        Live screen = game.hostBrowser.live(game.code, "display");
        screen.first();
        crowd.forEach(Live::drop);
    }

    @Test
    void oneSessionCannotHoldEndlessConnections() {
        Game game = new Game();
        Browser asha = game.player("Asha");
        List<Live> open = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            open.add(asha.live(game.code, "participant"));
            open.getLast().first();
        }
        assertThat(asha.live(game.code, "participant").closeCode()).isEqualTo(4429);
        // Somebody else is not affected, and a place is free again once a connection goes.
        game.playing("Bilal").first();
    }

    @Test
    void oversizedRequestsAreRefusedUnread() {
        Browser.Response r = browser().post("/rooms", settings(Map.of("name", "x".repeat(70_000))));
        assertThat(r.status()).isEqualTo(413);
        Game game = new Game();
        game.host.sendText("x".repeat(30_000));
        assertThat(game.host.closeCode()).isEqualTo(1009);
    }

    @Test
    void cleanUpRemovesWhatHasExpiredAndOnlyThat() {
        Game old = new Game(), fresh = new Game();
        jdbc.sql("UPDATE rooms SET expires_at = now() - interval '1 day' WHERE code = ?").param(old.code).update();
        jdbc.sql("INSERT INTO account_codes VALUES ('expired', null, now() - interval '1 day'), ('valid', null, now() + interval '3650 days') ON CONFLICT DO NOTHING").update();
        jdbc.sql("INSERT INTO audit_log (at, actor, action) VALUES (now() - interval '9999 days', 'x', 'ancient')").update();
        // Whichever replica claimed the hourly clean-up already did it; this one may go now.
        jdbc.sql("UPDATE jobs SET next_run_at = '-infinity'").update();
        ReflectionTestUtils.invokeMethod(context.getBean("roomService"), "deleteExpired");
        assertThat(jdbc.sql("SELECT code FROM rooms WHERE code IN (?, ?)").param(old.code).param(fresh.code).query(String.class).list()).containsExactly(fresh.code);
        assertThat(jdbc.sql("SELECT code_hash FROM account_codes WHERE code_hash IN ('expired', 'valid')").query(String.class).list()).containsExactly("valid");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'ancient'").query(Long.class).single()).isZero();
        jdbc.sql("DELETE FROM account_codes WHERE code_hash = 'valid'").update();
    }
}
