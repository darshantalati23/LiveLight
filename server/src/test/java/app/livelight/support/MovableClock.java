package app.livelight.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Real time plus an offset, so a test can jump past a deadline instead of sleeping. */
public class MovableClock extends Clock {

    private volatile Duration offset = Duration.ZERO;
    private volatile Instant frozen;

    public synchronized void advance(Duration by) {
        if (frozen == null) offset = offset.plus(by);
        else frozen = frozen.plus(by);
    }

    public AutoCloseable freeze() {
        frozen = Instant.ofEpochMilli(millis());
        return () -> frozen = null;
    }

    @Override
    public Instant instant() {
        Instant fixed = frozen;
        return fixed == null ? Instant.now().plus(offset) : fixed;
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
