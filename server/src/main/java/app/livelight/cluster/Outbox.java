package app.livelight.cluster;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import app.livelight.cluster.Bus.Notice;
import app.livelight.shared.Metrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * The transactional outbox. See docs/adr/0022.
 *
 * A change and the note that it happened are written in one transaction, so there is
 * never a committed change that nobody will hear about, and never a notice for a change
 * that was rolled back. A relay on every replica then sends the notes to Redis.
 *
 * The guarantee is "at least once to Redis", not "exactly once to every screen": a relay
 * can crash after sending and before crossing a note off, and it is then sent again.
 * That is harmless, because a notice only says "room R is now at version V" and replicas
 * ignore versions they have already shown. Redis itself may still lose a notice on its
 * way to a replica; reconciliation in RoomPublisher covers that.
 */
@Component
public class Outbox implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private static final int BATCH = 100;

    private final JdbcClient jdbc;
    private final Bus bus;
    /** How long a claimed note stays hidden from other relays. A relay that dies frees its notes when this runs out. */
    private final Duration lease;
    /** Test only: halts this process after sending and before crossing off, the window this design must survive. */
    private final boolean crashAfterSend;
    private final Semaphore wake = new Semaphore(0);
    /**
     * The last sample of the table, taken by sample() on its own schedule. Both gauges read
     * this one record, so they always describe the same moment and neither depends on
     * whether, or in what order, Prometheus asks for the other (P4-003).
     */
    private volatile Sample latest = new Sample(Double.NaN, Double.NaN);
    private final Counter sent;
    private final Counter failures;
    private final Counter reclaimed;
    private final Timer lag;
    private volatile Thread relay;
    private volatile boolean stopping;
    /** Off only in a test that needs a replica whose notes are left for the others to send. */
    private final boolean relaying;

    Outbox(JdbcClient jdbc, Bus bus, MeterRegistry meters, @Value("${livelight.outbox.lease-ms:10000}") long leaseMs,
           @Value("${livelight.test.crash-after-send:false}") boolean crashAfterSend,
           @Value("${livelight.outbox.relay:true}") boolean relaying) {
        this.relaying = relaying;
        this.jdbc = jdbc;
        this.bus = bus;
        this.lease = Duration.ofMillis(leaseMs);
        this.crashAfterSend = crashAfterSend;
        this.sent = Counter.builder("livelight.outbox.sent").description("Notices handed to Redis").register(meters);
        this.failures = Counter.builder("livelight.outbox.failures").description("Attempts to reach Redis that failed").register(meters);
        this.reclaimed = Counter.builder("livelight.outbox.reclaimed")
                .description("Notices claimed again after an earlier claim failed or its lease ran out").register(meters);
        this.lag = Timer.builder("livelight.outbox.lag").description("From the commit that wrote a notice to Redis accepting it")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        Gauge.builder("livelight.outbox.pending", () -> latest.pending()).description("Notices not yet handed to Redis").register(meters);
        Gauge.builder("livelight.outbox.oldest.age", () -> latest.oldestSeconds()).baseUnit("seconds")
                .description("Age of the oldest notice not yet handed to Redis; 0 when none wait").register(meters);
    }

    private record Sample(double pending, double oldestSeconds) {
    }

    /**
     * Notes, inside the caller's transaction, that a room changed. Written just before
     * the commit, so it carries the version the room ends with, whatever ran before it.
     *
     * @param access true when someone's access may have ended, so replicas check their sockets
     */
    public void add(UUID roomId, boolean access) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) throw new IllegalStateException("The outbox needs a transaction");
        String key = "outbox " + roomId;
        // One note per room and transaction is enough; an access note wins over a plain one.
        Boolean earlier = (Boolean) TransactionSynchronizationManager.getResource(key);
        if (earlier != null) {
            if (access && !earlier) {
                TransactionSynchronizationManager.unbindResource(key);
                TransactionSynchronizationManager.bindResource(key, true);
            }
            return;
        }
        TransactionSynchronizationManager.bindResource(key, access);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                boolean forAccess = (Boolean) TransactionSynchronizationManager.getResource(key);
                // A deleted room has no version. -1 makes every replica look at it and find it gone.
                jdbc.sql("""
                        INSERT INTO outbox (room_id, room_version, kind)
                        VALUES (?, COALESCE((SELECT version FROM rooms WHERE id = ?), -1), ?)""")
                        .param(roomId).param(roomId).param(forAccess ? "ACCESS" : "ROOM").update();
            }

            @Override
            public void afterCompletion(int status) {
                TransactionSynchronizationManager.unbindResourceIfPossible(key);
                // The local relay sends at once instead of waiting for its next look.
                if (status == STATUS_COMMITTED) wake.release();
            }
        });
    }

    // ---- The relay ----

    /** @param attempts how many times it has been claimed, this time included; above 1 means an earlier claim did not finish */
    private record Claimed(long id, UUID roomId, long version, String kind, int attempts, long ageMs) {
    }

    /**
     * Claims a batch, sends it, crosses it off. The claim is one short statement: no lock
     * or connection is held while Redis is being called. SKIP LOCKED lets every replica's
     * relay work at once without waiting for each other or taking the same notes.
     */
    int relayOnce() {
        // The cutoff is statement_timestamp(), fixed for the statement, so PostgreSQL can use the
        // (available_at, id) index. clock_timestamp() changes during a scan, so the planner may not
        // use it as an index bound: with 30,000 notes held back after a Redis outage, Phase 4 read
        // and filtered every one of them on each claim (7.4 ms against 0.6 ms, docs/performance-results.md).
        // A note that becomes due while this statement runs is simply claimed by the next one.
        // The lease itself still starts at clock_timestamp(), the moment of the claim.
        List<Claimed> batch = jdbc.sql("""
                UPDATE outbox SET available_at = clock_timestamp() + ? * interval '1 millisecond', attempts = attempts + 1
                WHERE id IN (SELECT id FROM outbox WHERE available_at <= statement_timestamp() ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, room_id, room_version, kind, attempts,
                          (EXTRACT(EPOCH FROM clock_timestamp() - created_at) * 1000)::bigint AS age_ms""")
                .param(lease.toMillis()).param(BATCH)
                .query((rs, i) -> new Claimed(rs.getLong("id"), rs.getObject("room_id", UUID.class), rs.getLong("room_version"),
                        rs.getString("kind"), rs.getInt("attempts"), rs.getLong("age_ms")))
                .list();
        List<Long> done = new ArrayList<>();
        long claimedAt = System.nanoTime();
        for (int i = 0; i < batch.size(); i++) {
            Claimed c = batch.get(i);
            if (c.attempts() > 1) reclaimed.increment();
            try {
                // Every replica subscribes, this one included. Nobody hearing it means nobody would ever know.
                if (bus.send(Notice.room(c.roomId(), c.version(), c.kind().equals("ACCESS"), bus.me())) == 0)
                    throw new IllegalStateException("no replica is subscribed yet");
                done.add(c.id());
                sent.increment();
                // Database time at the claim, plus this process's time since: no clocks are compared.
                lag.record(Duration.ofMillis(c.ageMs()).plusNanos(System.nanoTime() - claimedAt));
                if (crashAfterSend) Runtime.getRuntime().halt(70);
            } catch (RuntimeException e) {
                failures.increment();
                // This note and the rest of the batch are offered again in a second, to any relay,
                // rather than when the claim runs out. A growing gap would only delay a recovered Redis.
                Long[] unsent = batch.subList(i, batch.size()).stream().map(Claimed::id).toArray(Long[]::new);
                jdbc.sql("UPDATE outbox SET available_at = clock_timestamp() + interval '1 second', last_error = CASE WHEN id = ? THEN ? ELSE last_error END WHERE id = ANY(?)")
                        .param(c.id()).param(e.toString()).param(unsent).update();
                log.warn("Could not send room {} version {} to Redis: {}", c.roomId(), c.version(), e.toString());
                break;
            }
        }
        if (!done.isEmpty()) jdbc.sql("DELETE FROM outbox WHERE id = ANY(?)").param(done.toArray(Long[]::new)).update();
        return done.size();
    }

    private void relayLoop() {
        // stopping is checked too, in case a database call swallowed the interrupt.
        while (!stopping && !Thread.currentThread().isInterrupted()) {
            try {
                // A full batch means more may be waiting; otherwise wait for a local commit or look again shortly,
                // since another replica may have written notes and died before sending them.
                if (relayOnce() < BATCH) {
                    wake.tryAcquire(bus.healthy() ? 500 : 2_000, TimeUnit.MILLISECONDS);
                    wake.drainPermits();
                }
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException | Error e) {
                // Whatever went wrong, this relay keeps trying: stopping silently would leave its notes to the others.
                failures.increment();
                log.warn("Outbox relay failed: {}", e.toString());
                try {
                    Thread.sleep(1_000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    /**
     * One statement reads both numbers, every two seconds, whether or not anyone scrapes.
     * A failed read shows NaN for both rather than an old number that looks healthy.
     */
    @Scheduled(initialDelay = 1_000, fixedDelay = 2_000)
    void sample() {
        try {
            latest = jdbc.sql("SELECT count(*) AS n, COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - min(created_at)), 0) AS age FROM outbox")
                    .query((rs, i) -> new Sample(rs.getLong("n"), rs.getDouble("age"))).single();
        } catch (RuntimeException e) {
            latest = new Sample(Double.NaN, Double.NaN);
        }
    }

    /**
     * Notes older than a day are no use to anyone: every screen has read the room since.
     * They are removed with a warning rather than in silence. Only one replica does it at a time.
     */
    @Scheduled(initialDelay = 120_000, fixedRate = 3_600_000)
    void forgetStale() {
        int removed = jdbc.sql("DELETE FROM outbox WHERE created_at < clock_timestamp() - interval '1 day'").update();
        if (removed > 0) log.warn("Removed {} notices that could not be sent for a day", removed);
    }

    // ---- Lifecycle: the relay runs while the application does ----

    @Override
    public void start() {
        if (!relaying) return;
        stopping = false;
        relay = Thread.ofVirtual().name("outbox-relay").start(this::relayLoop);
    }

    @Override
    public void stop() {
        stopping = true;
        Thread running = relay;
        relay = null;
        if (running != null) running.interrupt();
    }

    @Override
    public boolean isRunning() {
        return relay != null;
    }
}
