package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import app.livelight.support.Browser;
import app.livelight.support.Cluster;
import app.livelight.support.Cluster.Replica;
import app.livelight.support.Infrastructure;
import app.livelight.support.Live;
import app.livelight.support.Live.Ack;
import io.lettuce.core.RedisClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import tools.jackson.databind.JsonNode;

/**
 * Three LiveLight processes behind no load balancer at all: each test chooses which
 * replica every browser talks to, so that "a player on B sees what the host on A did"
 * is tested for certain rather than by luck. See docs/testing.md.
 *
 * Replica B's own clock runs four seconds fast and C's four seconds slow. They still
 * agree on every deadline, because each takes its time from the database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClusterTest {

    private Cluster cluster;
    private Replica a, b, c;
    private Replica[] all;

    @BeforeAll
    void startThreeReplicasTogether() throws Exception {
        cluster = new Cluster();
        a = cluster.start("a");
        b = cluster.start("b", "--livelight.test.clock-skew-ms=4000");
        c = cluster.start("c", "--livelight.test.clock-skew-ms=-4000");
        all = new Replica[] {a, b, c};
        cluster.awaitReady(all);
    }

    @AfterAll
    void stop() throws Exception {
        cluster.close();
    }

    // ---- Helpers: a room, and people on chosen replicas ----

    private static Map<String, Object> settings(Map<String, ?> changes) {
        Map<String, Object> s = new HashMap<>(Map.of("name", "Cluster quiz", "capacity", 200, "lateJoin", true, "requireApproval", false,
                "passcode", "", "leaderboard", "live", "spectators", true, "questionSeconds", 0, "answerSeconds", 0));
        s.put("questions", 10);
        s.put("scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5));
        s.putAll(changes);
        return s;
    }

    private static Map<String, ?> stage(String mode, String policy, int captureMs) {
        return Map.of("name", "Stage", "mode", mode, "teamPolicy", policy, "questions", 10, "captureMs", captureMs,
                "qualifyCount", 0, "scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5));
    }

    private final class Game {
        final Browser hostBrowser;
        final String code;
        final String recoveryKey;
        final Live host;

        Game(Replica on, Map<String, ?> changes) {
            hostBrowser = new Browser(on.port);
            Browser.Response created = hostBrowser.post("/rooms", settings(changes));
            if (created.status() != 201) throw new AssertionError(created);
            code = created.body().path("code").stringValue();
            recoveryKey = created.body().path("recoveryKey").stringValue();
            host = hostBrowser.live(code, "host");
            host.first();
        }

        Browser player(Replica on, String name) {
            Browser p = new Browser(on.port);
            Browser.Response joined = p.join(code, name);
            if (joined.status() != 204) throw new AssertionError(joined);
            return p;
        }

        Live playing(Replica on, String name) {
            Live live = player(on, name).live(code, "participant");
            live.first();
            return live;
        }

        /** The same host browser, talking to another replica. */
        Live hostOn(Replica on) {
            Live live = hostBrowser.movedTo(on.port).live(code, "host");
            live.first();
            return live;
        }

        String arm() {
            ok(host.send("round.arm", null, Map.of("practice", false)));
            return host.within(10, s -> phase(s).equals("armed")).at("/game/round/id").stringValue();
        }

        /** A screen that shows only what everyone may see. */
        Live screen(Replica on) {
            Live live = new Browser(on.port).live(code, "display");
            live.first();
            return live;
        }
    }

    private static void ok(Ack ack) {
        if (!ack.accepted()) throw new AssertionError("Refused: " + ack);
    }

    private static String phase(JsonNode s) {
        return s.at("/game/phase").asString("");
    }

    private static boolean connected(JsonNode hostView, String name) {
        for (JsonNode p : hostView.path("people")) if (p.path("name").stringValue().equals(name)) return p.path("connected").booleanValue();
        return false;
    }

    private static String id(Live player) {
        return player.first().at("/me/id").stringValue();
    }

    // ---- Delivery and presence across replicas ----

    @Test
    void whatTheHostDoesOnOneReplicaReachesScreensOnTheOthers() {
        Game game = new Game(a, Map.of());
        Live asha = game.playing(b, "Asha");
        Live bilal = game.playing(c, "Bilal");
        Live projector = game.screen(c);
        // Presence crosses replicas: the host on A sees players whose sockets are on B and C.
        game.host.within(10, s -> connected(s, "Asha") && connected(s, "Bilal"));
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        for (Live screen : List.of(asha, bilal, projector)) screen.within(5, s -> phase(s).equals("armed"));
        // A press on B is judged on A, and the result reaches C.
        ok(asha.send("buzz", attempt, Map.of()));
        game.host.within(5, s -> phase(s).equals("answering"));
        ok(game.host.send("judge", attempt, Map.of("result", "correct")));
        projector.within(5, s -> s.at("/game/standings/0/name").asString("").equals("Asha") && s.at("/game/standings/0/score").longValue() == 10);
    }

    @Test
    void aSecondTabKeepsSomeoneConnectedAndTheLastOneLeavingIsSeenEverywhere() {
        Game game = new Game(a, Map.of());
        Browser asha = game.player(b, "Asha");
        Live first = asha.live(game.code, "participant");
        Live second = asha.movedTo(c.port).live(game.code, "participant");
        first.first();
        second.first();
        game.host.within(10, s -> connected(s, "Asha"));
        first.drop();
        // Longer than the two-second grace for a reload: still connected through C.
        Cluster.pause(4_000);
        assertThat(connected(game.hostBrowser.get("/rooms/" + game.code + "/snapshot?role=host").body(), "Asha")).isTrue();
        second.drop();
        game.host.within(10, s -> !connected(s, "Asha"));
    }

    // ---- One winner, one score, one effect, whichever replica ----

    @Test
    void fiftyOnePlayersOnThreeReplicasPressAtOnceAndOneWins() throws Exception {
        Game game = new Game(a, Map.of());
        List<Live> players = new ArrayList<>();
        List<Live> screens = List.of(game.screen(a), game.screen(b), game.screen(c));
        for (int i = 0; i < 51; i++) players.add(game.playing(all[i % 3], "Player " + i));
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        for (Live p : players) p.within(10, s -> phase(s).equals("armed"));
        List<Ack> acks = pressTogether(players, attempt);
        assertThat(acks.stream().filter(Ack::accepted)).hasSize(1);
        assertThat(cluster.number("SELECT count(*) FROM buzzes WHERE attempt_id = ?::uuid", attempt)).isEqualTo(1);
        String winner = game.host.within(10, s -> phase(s).equals("answering")).at("/game/round/buzz/name").stringValue();
        for (Live screen : screens) screen.within(5, s -> s.at("/game/round/buzz/name").asString("").equals(winner));
    }

    @Test
    void teamMembersOnDifferentReplicasTakeOneRankedPlaceEach() throws Exception {
        Game game = new Game(a, Map.of("participation", "team", "teamNames", List.of("Red", "Blue", "Green"),
                "stages", List.of(stage("ranked", "any", 1_500))));
        List<Live> players = new ArrayList<>();
        for (int i = 0; i < 18; i++) {
            Live p = game.playing(all[i % 3], "Member " + i);
            String team = game.host.first().at("/teams/" + (i % 3) + "/id").stringValue();
            ok(game.host.send("team.assign", null, Map.of("participantId", id(p), "teamId", team)));
            players.add(p);
        }
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        for (Live p : players) p.within(10, s -> phase(s).equals("armed"));
        List<Ack> acks = pressTogether(players, attempt);
        assertThat(acks.stream().filter(Ack::accepted)).hasSize(3);
        assertThat(cluster.number("SELECT count(DISTINCT contestant_id) FROM buzzes WHERE attempt_id = ?::uuid", attempt)).isEqualTo(3);
        assertThat(cluster.number("SELECT max(position) FROM buzzes WHERE attempt_id = ?::uuid", attempt)).isEqualTo(3);
        game.host.within(10, s -> phase(s).equals("answering") && s.path("queue").size() == 3);
    }

    @Test
    void aReboundExclusionHoldsOnEveryReplica() {
        Game game = new Game(a, Map.of("stages", List.of(stage("rebound", "any", 1_000))));
        Browser asha = game.player(b, "Asha");
        Live ashaOnB = asha.live(game.code, "participant");
        Live bilal = game.playing(c, "Bilal");
        ashaOnB.first();
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        ashaOnB.within(5, s -> phase(s).equals("armed"));
        ok(ashaOnB.send("buzz", attempt, Map.of()));
        ok(game.host.send("judge", attempt, Map.of("result", "incorrect")));
        ok(game.host.send("round.reopen", attempt, Map.of()));
        // The reopened attempt, not the first one, which the host's screen may still show for a moment.
        String again = game.host.within(5, s -> phase(s).equals("armed") && !s.at("/game/round/id").stringValue().equals(attempt))
                .at("/game/round/id").stringValue();
        // Asha tries again through another replica: still out of this question.
        Live ashaOnC = asha.movedTo(c.port).live(game.code, "participant");
        ashaOnC.within(5, s -> s.at("/game/round/id").stringValue().equals(again));
        assertThat(ashaOnC.send("buzz", again, Map.of()).accepted()).isFalse();
        bilal.within(5, s -> s.at("/game/round/id").stringValue().equals(again));
        ok(bilal.send("buzz", again, Map.of()));
    }

    @Test
    void twoOrganisersOnDifferentReplicasJudgeOneAnswerOnce() throws Exception {
        Game game = new Game(a, Map.of());
        String token = game.hostBrowser.post("/rooms/" + game.code + "/cohosts", Map.of("name", "Meera", "role", "scorekeeper",
                "permissions", List.of("adjudicate", "award", "correct", "history"))).body().path("token").stringValue();
        Browser meera = new Browser(b.port);
        assertThat(meera.post("/rooms/" + game.code + "/cohost-sessions", Map.of("token", token)).status()).isEqualTo(204);
        Live desk = meera.live(game.code, "cohost");
        desk.first();
        Live asha = game.playing(c, "Asha");
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        asha.within(5, s -> phase(s).equals("armed"));
        ok(asha.send("buzz", attempt, Map.of()));
        desk.within(5, s -> phase(s).equals("answering"));
        var byHost = game.host.sendAsync(UUID.randomUUID(), "judge", attempt, Map.of("result", "correct"));
        var byMeera = desk.sendAsync(UUID.randomUUID(), "judge", attempt, Map.of("result", "correct"));
        List<Ack> both = List.of(byHost.get(), byMeera.get());
        assertThat(both.stream().filter(Ack::accepted)).hasSize(1);
        assertThat(cluster.number("SELECT count(*) FROM score_entries e JOIN buzzes z ON z.id = e.buzz_id WHERE z.attempt_id = ?::uuid", attempt)).isEqualTo(1);
    }

    @Test
    void aCommandRetriedThroughAnotherReplicaHasNoSecondEffect() {
        Game game = new Game(a, Map.of());
        game.playing(b, "Asha");
        ok(game.host.send("event.start"));
        Live hostOnB = game.hostOn(b);
        Live hostOnC = game.hostOn(c);
        UUID id = UUID.randomUUID();
        ok(game.host.send(id, "round.arm", null, Map.of("practice", false)));
        Ack retried = hostOnB.send(id, "round.arm", null, Map.of("practice", false));
        assertThat(retried.accepted()).isTrue();
        assertThat(retried.duplicate()).isTrue();
        assertThat(hostOnC.send(id, "round.arm", null, Map.of("practice", true)).code()).isEqualTo("COMMAND_ID_CONFLICT");
        assertThat(cluster.number("SELECT count(*) FROM attempts t JOIN rooms r ON r.id = t.room_id WHERE r.code = ?", game.code)).isEqualTo(1);
    }

    // ---- Access ends everywhere ----

    @Test
    void aRecoveredRoomClosesTheOldHostsDesksOnEveryReplica() {
        Game game = new Game(a, Map.of());
        Live oldOnB = game.hostOn(b);
        Browser laptop = new Browser(c.port);
        assertThat(laptop.post("/rooms/" + game.code + "/host-sessions", Map.of("recoveryKey", game.recoveryKey)).status()).isEqualTo(204);
        assertThat(game.host.closeCodeWithin(10)).isEqualTo(4401);
        assertThat(oldOnB.closeCodeWithin(10)).isEqualTo(4401);
        assertThat(game.hostBrowser.movedTo(c.port).get("/rooms/" + game.code + "/snapshot?role=host").status()).isEqualTo(401);
    }

    @Test
    void aCoHostRemovedOnOneReplicaIsCutOffOnAnotherAndLosesPermissionsAtOnce() {
        Game game = new Game(a, Map.of());
        Live asha = game.playing(c, "Asha");
        Browser meera = helper(game, "Meera", b);
        Browser ravi = helper(game, "Ravi", c);
        Live meeraDesk = meera.live(game.code, "cohost");
        Live raviDesk = ravi.live(game.code, "cohost");
        meeraDesk.first();
        raviDesk.first();
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        asha.within(5, s -> phase(s).equals("armed"));
        ok(asha.send("buzz", attempt, Map.of()));
        raviDesk.within(5, s -> phase(s).equals("answering"));

        // Ravi loses judging while an answer is waiting; the next judgement through C is refused.
        String raviId = cohostId(game, "Ravi");
        assertThat(game.hostBrowser.put("/rooms/" + game.code + "/cohosts/" + raviId,
                Map.of("role", "assistant", "permissions", List.of("participants"))).status()).isEqualTo(204);
        assertThat(raviDesk.send("judge", attempt, Map.of("result", "correct")).code()).isEqualTo("FORBIDDEN");

        // Meera is removed through A while her desk is open on B.
        assertThat(game.hostBrowser.delete("/rooms/" + game.code + "/cohosts/" + cohostId(game, "Meera")).status()).isEqualTo(204);
        assertThat(meeraDesk.closeCodeWithin(10)).isEqualTo(4401);
        assertThat(meera.get("/rooms/" + game.code + "/snapshot?role=cohost").status()).isEqualTo(401);
        assertThat(meera.live(game.code, "cohost").closeCodeWithin(10)).isEqualTo(4401);
    }

    private Browser helper(Game game, String name, Replica on) {
        String token = game.hostBrowser.post("/rooms/" + game.code + "/cohosts", Map.of("name", name, "role", "scorekeeper",
                "permissions", List.of("adjudicate", "award", "correct", "history"))).body().path("token").stringValue();
        Browser helper = new Browser(on.port);
        assertThat(helper.post("/rooms/" + game.code + "/cohost-sessions", Map.of("token", token)).status()).isEqualTo(204);
        return helper;
    }

    private static String cohostId(Game game, String name) {
        for (JsonNode c : game.host.within(10, s -> s.path("cohosts").toString().contains(name)).path("cohosts"))
            if (c.path("name").stringValue().equals(name)) return c.path("id").stringValue();
        throw new AssertionError(name);
    }

    // ---- Limits are shared ----

    @Test
    void fifteenGuessesSpreadOverThreeReplicasMeetOneLimit() throws Exception {
        Game game = new Game(a, Map.of());
        // Counts are per minute; all fifteen should fall in the same one.
        while (java.time.Instant.now().getEpochSecond() % 60 > 50) Cluster.pause(500);
        String address = new Browser(a.port).address;
        List<CompletableFuture<Integer>> tries = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            Browser guesser = new Browser(all[i % 3].port);
            guesser.address = address;
            tries.add(CompletableFuture.supplyAsync(() -> guesser.post("/rooms/" + game.code + "/host-sessions",
                    Map.of("recoveryKey", "AAAA-BBBB-CCCC-DDDD")).status()));
        }
        List<Integer> statuses = tries.stream().map(CompletableFuture::join).toList();
        assertThat(statuses.stream().filter(s -> s == 403)).hasSize(10);
        assertThat(statuses.stream().filter(s -> s == 429)).hasSize(5);
    }

    // ---- Time ----

    @Test
    void aTimerExpiresOnceAndOnTimeWhateverEachReplicasClockSays() {
        Game game = new Game(b, Map.of("questionSeconds", 3));
        Live asha = game.playing(c, "Asha");
        ok(game.host.send("event.start"));
        long opened = System.nanoTime();
        ok(game.host.send("round.arm", null, Map.of("practice", false)));
        asha.within(10, s -> phase(s).equals("resolved"));
        long seconds = Duration.ofNanos(System.nanoTime() - opened).toMillis();
        // B runs four seconds fast and C four seconds slow; their own clocks would give 0 or 7 seconds.
        assertThat(seconds).isBetween(2_500L, 4_500L);
        assertThat(cluster.number("SELECT count(*) FROM room_events e JOIN rooms r ON r.id = e.room_id WHERE r.code = ? AND e.data->>'action' = 'timer.expired'",
                game.code)).isEqualTo(1);
    }

    @Test
    void aRankedWindowClosesOnTimeAfterTheReplicaThatOpenedItDies() throws Exception {
        Replica d = cluster.start("d");
        cluster.awaitReady(d);
        Game game = new Game(a, Map.of("stages", List.of(stage("ranked", "any", 3_000))));
        Live asha = game.player(d, "Asha").live(game.code, "participant");
        asha.first();
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        asha.within(5, s -> phase(s).equals("armed"));
        ok(asha.send("buzz", attempt, Map.of()));
        cluster.kill(d);
        // Nobody on D is left to close the window; any other replica's sweep does it at the deadline.
        JsonNode answering = game.host.within(10, s -> phase(s).equals("answering"));
        assertThat(answering.path("queue").get(0).path("name").stringValue()).isEqualTo("Asha");
    }

    // ---- Failures ----

    @Test
    void aKilledReplicasPlayersShowAsGoneAndCarryOnThroughAnother() throws Exception {
        Replica e = cluster.start("e");
        cluster.awaitReady(e);
        Game game = new Game(a, Map.of());
        Browser asha = game.player(e, "Asha");
        Live onE = asha.live(game.code, "participant");
        String me = id(onE);
        game.host.within(10, s -> connected(s, "Asha"));
        cluster.kill(e);
        // E no longer confirms its sockets in Redis. Once their lease runs out, nobody counts them.
        game.host.within(30, s -> !connected(s, "Asha"));
        Live onB = asha.movedTo(b.port).live(game.code, "participant");
        assertThat(id(onB)).isEqualTo(me);
        game.host.within(10, s -> connected(s, "Asha"));
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        onB.within(5, s -> phase(s).equals("armed"));
        ok(onB.send("buzz", attempt, Map.of()));
    }

    @Test
    void aChangeCommittedByAReplicaThatDiesAtOnceStillReachesEveryone() throws Exception {
        // F writes its outbox notes but never sends them, as if it had died right after each commit.
        Replica f = cluster.start("f", "--livelight.outbox.relay=false");
        cluster.awaitReady(f);
        try (var notices = new Notices()) {
            Game game = new Game(f, Map.of());
            Live asha = game.playing(b, "Asha");
            ok(game.host.send("event.start"));
            ok(game.host.send("round.arm", null, Map.of("practice", false)));
            cluster.kill(f);
            asha.within(5, s -> phase(s).equals("armed"));
            long version = asha.version();
            // The note F wrote was sent by another replica's relay.
            notices.await(version, 10);
            assertThat(notices.senders(version)).doesNotContain("f");
            assertThat(cluster.number("SELECT count(*) FROM outbox")).isZero();
        }
    }

    @Test
    void aRelayThatDiesAfterSendingIsRepeatedHarmlessly() throws Exception {
        try (var notices = new Notices()) {
            for (int attempt = 0; attempt < 4; attempt++) {
                // G halts right after handing a note to Redis, before crossing it off.
                Replica g = cluster.start("g" + attempt, "--livelight.test.crash-after-send=true");
                cluster.awaitReady(g);
                Game game = new Game(g, Map.of());
                // Asha joins through A, so A sends that note; G's first is the start below.
                Live asha = game.playing(a, "Asha");
                game.host.sendAsync(UUID.randomUUID(), "event.start", null, Map.of());
                g.process().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                if (g.process().isAlive() || g.process().exitValue() != 70) {
                    // Another replica's relay won the race for that note. Try again.
                    cluster.kill(g);
                    continue;
                }
                JsonNode started = asha.within(10, s -> phase(s).equals("ready"));
                long version = asha.version();
                assertThat(started).isNotNull();
                // The note went out twice: once before the crash, once after the lease ran out.
                notices.awaitCount(version, 2, 15);
                // Asha's screen shows that version once; the duplicate cost nothing.
                Cluster.pause(1_000);
                assertThat(asha.eventsAt(version)).isEqualTo(1);
                return;
            }
            throw new AssertionError("The crashing relay never got to send first");
        }
    }

    @Test
    void withoutRedisEveryReplicaStaysCorrectAndCatchesUpAfterwards() {
        Game game = new Game(a, Map.of());
        Live asha = game.playing(b, "Asha");
        String token = game.hostBrowser.post("/rooms/" + game.code + "/cohosts", Map.of("name", "Meera", "role", "scorekeeper",
                "permissions", List.of("adjudicate", "award", "correct", "history"))).body().path("token").stringValue();
        Browser meera = new Browser(c.port);
        assertThat(meera.post("/rooms/" + game.code + "/cohost-sessions", Map.of("token", token)).status()).isEqualTo(204);
        Live meeraDesk = meera.live(game.code, "cohost");
        meeraDesk.first();
        ok(game.host.send("event.start"));
        cluster.redis.cut();
        try {
            // Screens are told live updates may lag.
            asha.within(15, s -> asha.lastEvent().path("degraded").booleanValue());
            // The host on A opens the buzzer; Asha on B finds out by reading the database.
            String attempt = game.arm();
            asha.within(5, s -> phase(s).equals("armed"));
            ok(asha.send("buzz", attempt, Map.of()));
            game.host.within(5, s -> phase(s).equals("answering"));
            // A removal still ends access on C: the next state C reads is checked against PostgreSQL.
            assertThat(game.hostBrowser.delete("/rooms/" + game.code + "/cohosts/" + cohostId(game, "Meera")).status()).isEqualTo(204);
            assertThat(meeraDesk.closeCodeWithin(10)).isEqualTo(4401);
        } finally {
            cluster.redis.restore();
        }
        asha.within(20, s -> !asha.lastEvent().path("degraded").booleanValue());
        // Notes written during the outage are sent once Redis is back.
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (cluster.number("SELECT count(*) FROM outbox") > 0 && System.nanoTime() < deadline) Cluster.pause(200);
        assertThat(cluster.number("SELECT count(*) FROM outbox")).isZero();
    }

    @Test
    void aHangingRedisSlowsNothingDown() {
        Game game = new Game(a, Map.of());
        Live asha = game.playing(b, "Asha");
        ok(game.host.send("event.start"));
        // Connections stay open but nothing comes back, as with a paused or overloaded Redis.
        cluster.redis.freeze();
        try {
            // The first command to meet the silence waits for its one-second timeout...
            game.player(b, "Ben");
            // ...after which B uses its fallbacks at once for a while, instead of waiting each time.
            for (String name : List.of("Chen", "Dia", "Eli", "Femi", "Gus")) {
                long started = System.nanoTime();
                game.player(b, name);
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(800));
            }
            String attempt = game.arm();
            asha.within(10, s -> phase(s).equals("armed"));
            long started = System.nanoTime();
            ok(asha.send("buzz", attempt, Map.of()));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(800));
            game.host.within(10, s -> phase(s).equals("answering"));
            asha.within(15, s -> asha.lastEvent().path("degraded").booleanValue());
        } finally {
            cluster.redis.restore();
        }
        asha.within(20, s -> !asha.lastEvent().path("degraded").booleanValue());
    }

    @Test
    void withoutPostgresNothingIsDecidedAndPlayResumesAfterwards() {
        Game game = new Game(a, Map.of());
        Live asha = game.playing(b, "Asha");
        ok(game.host.send("event.start"));
        String attempt = game.arm();
        asha.within(5, s -> phase(s).equals("armed"));
        cluster.postgres.cut();
        try {
            assertThat(asha.send("buzz", attempt, Map.of()).code()).isEqualTo("SERVICE_UNAVAILABLE");
        } finally {
            cluster.postgres.restore();
        }
        assertThat(cluster.number("SELECT count(*) FROM buzzes WHERE attempt_id = ?::uuid", attempt)).isZero();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        Ack pressed;
        do {
            pressed = asha.send("buzz", attempt, Map.of());
        } while (!pressed.accepted() && pressed.code().equals("SERVICE_UNAVAILABLE") && System.nanoTime() < deadline && sleep());
        ok(pressed);
        game.host.within(10, s -> phase(s).equals("answering"));
    }

    private static boolean sleep() {
        Cluster.pause(500);
        return true;
    }

    @Test
    void theReplicasStartedTogetherAndMigratedOnce() {
        // Flyway's own row for creating the schema has no version.
        assertThat(cluster.number("SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL")).isEqualTo(4);
        assertThat(cluster.number("SELECT count(DISTINCT version) FROM flyway_schema_history")).isEqualTo(4);
    }

    // ---- Tools ----

    /** Everyone presses at the same moment, each through their own replica. */
    private static List<Ack> pressTogether(List<Live> players, String attempt) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(players.size());
        try (var threads = Executors.newFixedThreadPool(players.size())) {
            List<Future<Ack>> results = new ArrayList<>();
            for (Live p : players) results.add(threads.submit(() -> {
                barrier.await();
                return p.send("buzz", attempt, Map.of());
            }));
            List<Ack> acks = new ArrayList<>();
            for (Future<Ack> r : results) acks.add(r.get());
            return acks;
        }
    }

    /** Listens on the notice channel, as a replica would, to see who sent what and how often. */
    private static final class Notices extends RedisPubSubAdapter<String, String> implements AutoCloseable {
        private static final tools.jackson.databind.json.JsonMapper JSON = new tools.jackson.databind.json.JsonMapper();
        private final RedisClient client = RedisClient.create(Infrastructure.REDIS);
        private final List<JsonNode> heard = new CopyOnWriteArrayList<>();
        private final io.lettuce.core.pubsub.StatefulRedisPubSubConnection<String, String> connection;

        Notices() {
            connection = client.connectPubSub();
            connection.addListener(this);
            connection.sync().subscribe("livelight:notices");
        }

        @Override
        public void message(String channel, String message) {
            JsonNode notice = JSON.readTree(message);
            if (!notice.path("kind").asString("").equals("BEAT")) heard.add(notice);
        }

        List<String> senders(long version) {
            return heard.stream().filter(n -> n.path("version").longValue() == version).map(n -> n.path("from").stringValue()).toList();
        }

        void await(long version, int seconds) {
            awaitCount(version, 1, seconds);
        }

        void awaitCount(long version, int count, int seconds) {
            long deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
            while (senders(version).size() < count) {
                if (System.nanoTime() > deadline) throw new AssertionError("Heard version " + version + " " + senders(version).size() + " times");
                Cluster.pause(100);
            }
        }

        @Override
        public void close() {
            connection.close();
            client.shutdown();
        }
    }
}
