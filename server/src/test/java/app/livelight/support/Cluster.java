package app.livelight.support;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Several real LiveLight servers, each its own JVM process, sharing one PostgreSQL and
 * one Redis. Both are reached through a FaultyProxy, so a test can take either away.
 *
 * The replicas use their own schema, created empty, so starting them together also
 * shows that Flyway lets only one of them migrate.
 */
public final class Cluster implements AutoCloseable {

    static final String SCHEMA = "cluster";
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();

    public final FaultyProxy postgres;
    public final FaultyProxy redis;
    private final String databaseUrl;
    private final Map<String, Replica> replicas = new ConcurrentHashMap<>();
    private volatile String lastHealth = "";

    /** One server process. `args` are kept so it can be started again the same way. */
    public static final class Replica {
        public final String name;
        public final int port;
        private final List<String> args;
        private Process process;

        Replica(String name, int port, List<String> args) {
            this.name = name;
            this.port = port;
            this.args = args;
        }

        public Process process() {
            return process;
        }
    }

    public Cluster() throws IOException, SQLException {
        URI db = URI.create(Infrastructure.DB.url().substring("jdbc:".length()));
        URI cache = URI.create(Infrastructure.REDIS);
        postgres = new FaultyProxy(db.getHost(), db.getPort());
        redis = new FaultyProxy(cache.getHost(), cache.getPort());
        databaseUrl = "jdbc:postgresql://127.0.0.1:" + postgres.port() + db.getPath() + "?currentSchema=" + SCHEMA;
        try (Connection c = direct(); var s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
        new File("target/cluster").mkdirs();
    }

    /** Starts a replica without waiting for it. Extra arguments are Spring properties, such as test faults. */
    public Replica start(String name, String... extra) throws IOException {
        int[] ports = freePorts(2);
        List<String> args = new ArrayList<>(List.of(
                "--spring.datasource.url=" + databaseUrl,
                "--spring.datasource.username=" + Infrastructure.DB.user(),
                "--spring.datasource.password=" + Infrastructure.DB.password(),
                "--spring.flyway.schemas=" + SCHEMA,
                "--spring.data.redis.url=redis://127.0.0.1:" + redis.port(),
                "--livelight.instance=" + name,
                "--livelight.replicas=3",
                "--livelight.secure-cookies=false",
                "--livelight.behind-proxy=true",
                "--livelight.registration=open",
                // Short, so a test sees a dead relay's notes picked up again within seconds.
                "--livelight.outbox.lease-ms=3000",
                // Each replica's private metrics listener needs a port of its own on this one machine.
                "--management.server.port=" + ports[1]));
        args.addAll(List.of(extra));
        Replica replica = new Replica(name, ports[0], args);
        launch(replica);
        replicas.put(name, replica);
        return replica;
    }

    private void launch(Replica r) throws IOException {
        List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElse("java"),
                "-Xmx320m", "-XX:TieredStopAtLevel=1", "-cp", System.getProperty("java.class.path"),
                "app.livelight.LiveLightApplication", "--server.port=" + r.port));
        command.addAll(r.args);
        r.process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(new File("target/cluster/" + r.name + ".log"))).start();
    }

    /** Waits until every replica answers its health check, which it does only after migrations. */
    public void awaitReady(Replica... list) {
        long deadline = System.nanoTime() + Duration.ofSeconds(150).toNanos();
        for (Replica r : list) {
            while (!healthy(r)) {
                if (!r.process.isAlive()) throw new AssertionError(r.name + " exited with " + r.process.exitValue() + "; see target/cluster/" + r.name + ".log");
                if (System.nanoTime() > deadline)
                    throw new AssertionError(r.name + " did not start (" + lastHealth + "); see target/cluster/" + r.name + ".log");
                pause(200);
            }
        }
    }

    public boolean healthy(Replica r) {
        try {
            var reply = HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + r.port + "/actuator/health"))
                    .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString());
            lastHealth = reply.statusCode() + " " + reply.body();
            return reply.statusCode() == 200;
        } catch (IOException e) {
            lastHealth = e.toString();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** As a crash: no shutdown hooks, no goodbye. */
    public void kill(Replica r) throws InterruptedException {
        r.process.destroyForcibly().waitFor();
    }

    public void restart(Replica r) throws IOException {
        if (r.process.isAlive()) throw new IllegalStateException(r.name + " is still running");
        launch(r);
        awaitReady(r);
    }

    /** A number from the database, read directly rather than through the proxy. */
    public long number(String sql, Object... params) {
        try (Connection c = direct(); var s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) s.setObject(i + 1, params[i]);
            try (var rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public void execute(String sql, Object... params) {
        try (Connection c = direct(); var s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) s.setObject(i + 1, params[i]);
            s.execute();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Connection direct() throws SQLException {
        Connection c = DriverManager.getConnection(Infrastructure.DB.url(), Infrastructure.DB.user(), Infrastructure.DB.password());
        try (var s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS " + SCHEMA + "; SET search_path TO " + SCHEMA);
        }
        return c;
    }

    /**
     * Ports nothing listens on, all held open together while chosen so that two of them can never
     * be the same one, as could happen when each was chosen on its own.
     */
    private static int[] freePorts(int count) throws IOException {
        ServerSocket[] sockets = new ServerSocket[count];
        try {
            int[] ports = new int[count];
            for (int i = 0; i < count; i++) {
                sockets[i] = new ServerSocket(0);
                ports[i] = sockets[i].getLocalPort();
            }
            return ports;
        } finally {
            for (ServerSocket s : sockets) if (s != null) s.close();
        }
    }

    public static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() throws IOException {
        for (Replica r : replicas.values()) if (r.process != null) r.process.destroyForcibly();
        // Waited for, so no replica outlives the tests holding ports or connections.
        for (Replica r : replicas.values()) {
            try {
                if (r.process != null) r.process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        postgres.close();
        redis.close();
    }
}
