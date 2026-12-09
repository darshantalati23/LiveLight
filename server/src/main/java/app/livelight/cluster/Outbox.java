package app.livelight.cluster;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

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
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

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
    private final AtomicLong oldestPendingMs = new AtomicLong();
    private final Counter sent;
    private final Counter failures;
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
        Gauge.builder("livelight.outbox.pending", this::pending).description("Notices not yet handed to Redis").register(meters);
        Gauge.builder("livelight.outbox.oldest.age", () -> oldestPendingMs.get() / 1000.0).baseUnit("seconds").register(meters);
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

    private record Claimed(long id, UUID roomId, long version, String kind) {
    }

    /**
     * Claims a batch, sends it, crosses it off. The claim is one short statement: no lock
     * or connection is held while Redis is being called. SKIP LOCKED lets every replica's
     * relay work at once without waiting for each other or taking the same notes.
     */
    int relayOnce() {
        List<Claimed> batch = jdbc.sql("""
                UPDATE outbox SET available_at = clock_timestamp() + ? * interval '1 millisecond', attempts = attempts + 1
                WHERE id IN (SELECT id FROM outbox WHERE available_at <= clock_timestamp() ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, room_id, room_version, kind""")
                .param(lease.toMillis()).param(BATCH)
                .query((rs, i) -> new Claimed(rs.getLong("id"), rs.getObject("room_id", UUID.class), rs.getLong("room_version"), rs.getString("kind")))
                .list();
        List<Long> done = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            Claimed c = batch.get(i);
            try {
                // Every replica subscribes, this one included. Nobody hearing it means nobody would ever know.
                if (bus.send(Notice.room(c.roomId(), c.version(), c.kind().equals("ACCESS"), bus.me())) == 0)
                    throw new IllegalStateException("no replica is subscribed yet");
                done.add(c.id());
                sent.increment();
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

    private double pending() {
        try {
            var row = jdbc.sql("SELECT count(*) AS n, COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - min(created_at)) * 1000, 0) AS age FROM outbox")
                    .query((rs, i) -> new long[] {rs.getLong("n"), rs.getLong("age")}).single();
            oldestPendingMs.set(row[1]);
            return row[0];
        } catch (RuntimeException e) {
            return Double.NaN;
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
