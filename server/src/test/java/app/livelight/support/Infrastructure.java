package app.livelight.support;

import java.sql.DriverManager;
import java.sql.SQLException;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The PostgreSQL and Redis every test in this JVM shares, whether it runs the server
 * in-process (ServerTest) or as separate processes (Cluster).
 */
public final class Infrastructure {

    public record Db(String url, String user, String password) {
    }

    public static final Db DB = database();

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
    public static final String REDIS = redis();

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

    private Infrastructure() {
    }
}
