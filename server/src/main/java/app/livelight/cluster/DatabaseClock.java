package app.livelight.cluster;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The time every replica uses: PostgreSQL's clock, read locally. See docs/adr/0028.
 *
 * Deadlines are decided by whichever replica happens to take the room lock, so all
 * replicas must agree on the time. Asking the database on every command would add a
 * round trip to every buzz, so each replica measures how far its own clock is from
 * the database's every few seconds and corrects by that much. The error is half the
 * fastest round trip, usually well under a millisecond on one host.
 *
 * SQL's now() is deliberately not used for deadlines: it is the time the transaction
 * began, which is before any wait for the room lock.
 */
@Component
public class DatabaseClock extends Clock {

    private static final Logger log = LoggerFactory.getLogger(DatabaseClock.class);

    /** The replica's own clock. Shifted only by the test setting that proves the correction works. */
    private final Clock local;
    private final JdbcClient jdbc;
    private volatile Duration offset = Duration.ZERO;
    private volatile Duration uncertainty = Duration.ofDays(1);
    /** When the offset was last measured; a stale offset means deadlines rest on an old correction. */
    private volatile long calibratedAtMs;

    DatabaseClock(JdbcClient jdbc, MeterRegistry meters, @Value("${livelight.test.clock-skew-ms:0}") long skewMs) {
        this.jdbc = jdbc;
        this.local = Clock.offset(Clock.systemUTC(), Duration.ofMillis(skewMs));
        Gauge.builder("livelight.clock.offset", () -> offset.toNanos() / 1e6).baseUnit("milliseconds")
                .description("How far this replica's clock is from the database's").register(meters);
        Gauge.builder("livelight.clock.uncertainty", () -> uncertainty.toNanos() / 1e6).baseUnit("milliseconds").register(meters);
        Gauge.builder("livelight.clock.calibration.age", () -> calibratedAtMs == 0 ? Double.NaN : (System.currentTimeMillis() - calibratedAtMs) / 1000.0)
                .baseUnit("seconds").description("Since the offset to the database clock was last measured").register(meters);
        sync();
    }

    /** Three tries, keeping the one with the fastest round trip: the slower ones only add doubt. */
    @Scheduled(fixedDelay = 10_000, initialDelay = 10_000)
    void sync() {
        try {
            Duration bestRound = null;
            Duration bestOffset = offset;
            for (int i = 0; i < 3; i++) {
                Instant sent = local.instant();
                Instant database = jdbc.sql("SELECT clock_timestamp()").query(java.sql.Timestamp.class).single().toInstant();
                Instant received = local.instant();
                Duration round = Duration.between(sent, received);
                if (bestRound == null || round.compareTo(bestRound) < 0) {
                    bestRound = round;
                    // The database read its clock at about the middle of the round trip.
                    bestOffset = Duration.between(sent.plus(round.dividedBy(2)), database);
                }
            }
            offset = bestOffset;
            uncertainty = bestRound.dividedBy(2);
            calibratedAtMs = System.currentTimeMillis();
        } catch (RuntimeException e) {
            // Keep the last measurement. A database that cannot be reached cannot accept commands either.
            log.warn("Could not read the database clock: {}", e.toString());
        }
    }

    @Override
    public Instant instant() {
        return local.instant().plus(offset);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }
}
