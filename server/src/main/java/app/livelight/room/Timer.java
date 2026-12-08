package app.livelight.room;

import java.time.Duration;
import java.time.Instant;

/**
 * A countdown owned by the server. `endsAt` is set while it runs; while held,
 * or once expired, only `remainingMs` matters. Immutable: every method returns a new timer.
 */
public record Timer(String kind, long totalMs, long remainingMs, Instant endsAt, boolean heldByPause) {

    public static final String QUESTION = "question";
    public static final String ANSWER = "answer";

    /** Zero seconds means "no timer". */
    public static Timer start(String kind, int seconds, Instant now) {
        long ms = seconds * 1000L;
        return seconds == 0 ? null : new Timer(kind, ms, ms, now.plusMillis(ms), false);
    }

    public boolean running() {
        return endsAt != null;
    }

    /** The deadline itself counts as too late. */
    public boolean due(Instant now) {
        return running() && !now.isBefore(endsAt);
    }

    public Timer expire() {
        return new Timer(kind, totalMs, 0, null, false);
    }

    public Timer hold(Instant now, boolean byPause) {
        return running() ? new Timer(kind, totalMs, remainingAt(now), null, byPause) : this;
    }

    public Timer run(Instant now) {
        return running() || remainingMs == 0 ? this : new Timer(kind, totalMs, remainingMs, now.plusMillis(remainingMs), false);
    }

    public Timer add(int seconds, Instant now) {
        long ms = seconds * 1000L;
        long left = remainingAt(now) + ms;
        return new Timer(kind, totalMs + ms, left, running() ? now.plusMillis(left) : null, heldByPause);
    }

    /** Never rounds a live timer down to zero, which would make it unresumable. */
    private long remainingAt(Instant now) {
        return running() ? Math.max(1, Duration.between(now, endsAt).toMillis()) : remainingMs;
    }
}
