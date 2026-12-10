package app.livelight.shared;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * What PostgreSQL itself says about its connections, for the dashboards and alerts: one cheap
 * read of pg_stat_activity every ten seconds. Enough to see headroom against max_connections,
 * sessions waiting for a lock and the oldest open transaction without running a separate
 * exporter. Every replica reports the same database, so dashboards take the max, not the sum.
 *
 * HikariCP's own metrics (hikaricp_connections_*) cover each replica's pool from the inside.
 */
@Component
class DatabaseStats {

    private record Sample(double active, double idle, double idleInTransaction, double lockWaiting, double total, double max,
                          double oldestTransactionSeconds, double maintenance) {
        static final Sample UNKNOWN = new Sample(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
    }

    private final JdbcClient jdbc;
    private volatile Sample latest = Sample.UNKNOWN;

    DatabaseStats(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        String sessions = "livelight.db.sessions";
        Gauge.builder(sessions, () -> latest.active()).tag("state", "active").description("Sessions of this database by state").register(meters);
        Gauge.builder(sessions, () -> latest.idle()).tag("state", "idle").register(meters);
        Gauge.builder(sessions, () -> latest.idleInTransaction()).tag("state", "idle_in_transaction").register(meters);
        Gauge.builder("livelight.db.sessions.lock.waiting", () -> latest.lockWaiting()).description("Sessions waiting for a lock").register(meters);
        Gauge.builder("livelight.db.connections", () -> latest.total()).description("Connections to the server, every client counted").register(meters);
        Gauge.builder("livelight.db.connections.max", () -> latest.max()).description("PostgreSQL's max_connections").register(meters);
        Gauge.builder("livelight.db.transaction.oldest", () -> latest.oldestTransactionSeconds()).baseUnit("seconds")
                .description("Age of the oldest open transaction").register(meters);
        // Alerts are quiet while an administrator has the platform in maintenance.
        Gauge.builder("livelight.maintenance", () -> latest.maintenance()).description("1 while the platform is in maintenance").register(meters);
    }

    @Scheduled(initialDelay = 2_000, fixedDelay = 10_000)
    void sample() {
        try {
            latest = jdbc.sql("""
                    SELECT count(*) FILTER (WHERE datname = current_database() AND state = 'active') AS active,
                           count(*) FILTER (WHERE datname = current_database() AND state = 'idle') AS idle,
                           count(*) FILTER (WHERE datname = current_database() AND state LIKE 'idle in transaction%') AS idle_tx,
                           count(*) FILTER (WHERE datname = current_database() AND wait_event_type = 'Lock') AS lock_waiting,
                           count(*) FILTER (WHERE backend_type = 'client backend') AS total,
                           current_setting('max_connections')::int AS max,
                           COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - min(xact_start) FILTER (WHERE datname = current_database())), 0) AS oldest,
                           (SELECT maintenance FROM platform_settings) AS maintenance
                    FROM pg_stat_activity""")
                    .query((rs, i) -> new Sample(rs.getLong("active"), rs.getLong("idle"), rs.getLong("idle_tx"), rs.getLong("lock_waiting"),
                            rs.getLong("total"), rs.getInt("max"), rs.getDouble("oldest"), rs.getBoolean("maintenance") ? 1 : 0)).single();
        } catch (RuntimeException e) {
            // Shown as unknown rather than as an old value that looks healthy.
            latest = Sample.UNKNOWN;
        }
    }
}
