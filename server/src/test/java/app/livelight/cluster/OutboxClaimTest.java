package app.livelight.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import app.livelight.support.ServerTest;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The relay's claim, behind a large backlog of notes held back after failed sends (Phase 5:
 * the cutoff became statement_timestamp() so the availability index is used). Notes whose lease
 * ran out are claimed again and sent; notes held back stay exactly as they were.
 */
class OutboxClaimTest extends ServerTest {

    @Autowired
    MeterRegistry meters;

    @Test
    void expiredLeasesAreSentPromptlyBehindABacklogThatIsLeftAlone() throws InterruptedException {
        UUID marker = UUID.randomUUID();
        // 5,000 notes a failing relay pushed an hour into the future, as after a long Redis outage.
        jdbc.sql("""
                INSERT INTO outbox (room_id, room_version, kind, available_at, attempts, last_error)
                SELECT ?, n, 'ROOM', clock_timestamp() + interval '1 hour', 4, 'held back' FROM generate_series(1, 5000) n""")
                .param(marker).update();
        double reclaimedBefore = meters.counter("livelight.outbox.reclaimed").count();
        // Three notes claimed by a relay that died: their lease ran out a moment ago.
        UUID expired = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO outbox (room_id, room_version, kind, available_at, attempts)
                SELECT ?, -1, 'ROOM', clock_timestamp() - interval '1 second', 1 FROM generate_series(1, 3)""")
                .param(expired).update();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (count("room_id = ?", expired) > 0 && System.nanoTime() < deadline) Thread.sleep(100);
            assertThat(count("room_id = ?", expired)).as("expired leases sent and crossed off").isZero();
            assertThat(meters.counter("livelight.outbox.reclaimed").count() - reclaimedBefore).isGreaterThanOrEqualTo(3);
            // The held-back notes were neither claimed nor changed.
            assertThat(count("room_id = ? AND attempts = 4 AND available_at > clock_timestamp() + interval '50 minutes'", marker)).isEqualTo(5000);
        } finally {
            jdbc.sql("DELETE FROM outbox WHERE room_id IN (?, ?)").param(marker).param(expired).update();
        }
    }

    private long count(String where, UUID room) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE " + where).param(room).query(Long.class).single();
    }
}
