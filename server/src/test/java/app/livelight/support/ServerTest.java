package app.livelight.support;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import app.livelight.support.Live.Ack;

/**
 * Runs the whole server against a real PostgreSQL: the one in LIVELIGHT_TEST_DB_URL
 * if set, otherwise a throwaway Docker container. Never an in-memory substitute.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"livelight.secure-cookies=false", "livelight.behind-proxy=true", "livelight.registration=open",
                "livelight.admin-setup-code=" + ServerTest.SETUP_CODE})
@Import(ServerTest.TestClock.class)
public abstract class ServerTest {

    protected static final String SETUP_CODE = "a-setup-code-only-for-tests";
    protected static final String PASSWORD = "correct horse battery";

    protected record Db(String url, String user, String password) {
    }

    protected static final Db DB = database();

    private static Db database() {
        String url = System.getenv("LIVELIGHT_TEST_DB_URL");
        if (url != null) {
            Db db = new Db(url, System.getenv().getOrDefault("LIVELIGHT_TEST_DB_USER", "livelight"),
                    System.getenv().getOrDefault("LIVELIGHT_TEST_DB_PASSWORD", ""));
            // Rooms left by earlier runs would add up to the platform's limit of running events.
            try (var connection = DriverManager.getConnection(db.url(), db.user(), db.password()); var statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
            } catch (SQLException e) {
                throw new IllegalStateException("Cannot empty the test database", e);
            }
            return db;
        }
        var container = new PostgreSQLContainer("postgres:18-alpine");
        container.start();
        return new Db(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    /** Redis for notices, presence and limits: LIVELIGHT_TEST_REDIS_URL if set, otherwise a throwaway container. Emptied first. */
    protected static final String REDIS = redis();

    private static String redis() {
        String url = System.getenv("LIVELIGHT_TEST_REDIS_URL");
        if (url == null) {
            var container = new GenericContainer<>("redis:8-alpine").withExposedPorts(6379);
            container.start();
            url = "redis://" + container.getHost() + ":" + container.getMappedPort(6379);
        }
        var client = io.lettuce.core.RedisClient.create(url);
        try (var connection = client.connect()) {
            connection.sync().flushall();
        } finally {
            client.shutdown();
        }
        return url;
    }

    @DynamicPropertySource
    static void useDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.url", () -> REDIS);
        registry.add("spring.datasource.url", DB::url);
        registry.add("spring.datasource.username", DB::user);
        registry.add("spring.datasource.password", DB::password);
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    @LocalServerPort
    protected int port;
    @Autowired
    protected MovableClock clock;
    @Autowired
    protected JdbcClient jdbc;

    protected Browser browser() {
        return new Browser(port);
    }

    /** A browser signed in to a new account. */
    protected Browser organiser(String name) {
        Browser b = browser();
        Browser.Response made = b.post("/account", Map.of("email", email(), "name", name, "password", PASSWORD));
        if (made.status() != 204) throw new AssertionError(made);
        return b;
    }

    protected static String email() {
        return UUID.randomUUID() + "@example.test";
    }

    protected static String emailOf(Browser b) {
        return b.get("/account").body().at("/me/email").stringValue();
    }

    /** Someone with an hour of administration. */
    protected Browser admin() {
        Browser b = organiser("Admin");
        jdbc.sql("UPDATE accounts SET admin = true WHERE email = ?").param(emailOf(b)).update();
        if (b.post("/account/admin-session", Map.of("password", PASSWORD)).status() != 204) throw new AssertionError();
        return b;
    }

    protected static Map<String, Object> settings(Map<String, ?> changes) {
        Map<String, Object> s = new HashMap<>(Map.of("name", "Test quiz", "capacity", 100, "lateJoin", true, "requireApproval", false,
                "passcode", "", "leaderboard", "live", "spectators", true, "questionSeconds", 0, "answerSeconds", 0));
        s.put("questions", 10);
        s.put("scoring", Map.of("correct", 10, "incorrect", -5, "partial", 5));
        s.putAll(changes);
        return s;
    }

    /** A room with its host connected. */
    protected class Game {
        public final Browser hostBrowser;
        public final String code;
        public final String recoveryKey;
        public final Live host;

        public Game() {
            this(Map.of());
        }

        public Game(Map<String, ?> changes) {
            this(browser(), changes);
        }

        public Game(Browser creator, Map<String, ?> changes) {
            hostBrowser = creator;
            Browser.Response created = hostBrowser.post("/rooms", settings(changes));
            if (created.status() != 201) throw new AssertionError(created);
            code = created.body().path("code").stringValue();
            recoveryKey = created.body().path("recoveryKey").stringValue();
            host = hostBrowser.live(code, "host");
            host.first();
        }

        public Browser player(String name) {
            Browser b = browser();
            Browser.Response joined = b.join(code, name);
            if (joined.status() != 204) throw new AssertionError(joined);
            return b;
        }

        public Live playing(String name) {
            return player(name).live(code, "participant");
        }

        public void start() {
            ok(host.send("event.start"));
        }

        /** Opens the buzzer and returns the attempt's id. */
        public String arm() {
            ok(host.send("round.arm", null, Map.of("practice", false)));
            return host.untilPhase("armed").at("/game/round/id").stringValue();
        }

        public Ack judge(String attemptId, String result) {
            return host.send("judge", attemptId, Map.of("result", result));
        }

        public void next(String attemptId) {
            ok(host.send("round.next", attemptId, Map.of()));
            host.untilPhase("ready");
        }

        public long score(String name) {
            for (var row : browser().get("/rooms/" + code + "/snapshot?role=spectator").body().at("/game/standings"))
                if (row.path("name").stringValue().equals(name)) return row.path("score").longValue();
            throw new AssertionError("No score for " + name);
        }

        public long count(String table) {
            return jdbc.sql("SELECT count(*) FROM " + table + " t JOIN rooms r ON r.id = t.room_id WHERE r.code = ?")
                    .param(code).query(Long.class).single();
        }
    }

    protected static void ok(Ack ack) {
        if (!ack.accepted()) throw new AssertionError("Refused: " + ack);
    }

    protected static Ack buzz(Live player, String attemptId) {
        return player.send("buzz", attemptId, Map.of());
    }
}
