package app.livelight.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class TimerTest {

    private final Instant start = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void zeroSecondsMeansNoTimer() {
        assertThat(Timer.start(Timer.QUESTION, 0, start)).isNull();
    }

    @Test
    void theDeadlineItselfIsTooLate() {
        Timer timer = Timer.start(Timer.QUESTION, 10, start);
        assertThat(timer.due(start.plusMillis(9_999))).isFalse();
        assertThat(timer.due(start.plusMillis(10_000))).isTrue();
    }

    @Test
    void aHeldTimerKeepsItsRemainingTime() {
        Timer held = Timer.start(Timer.QUESTION, 10, start).hold(start.plusSeconds(4), false);
        assertThat(held.remainingMs()).isEqualTo(6_000);
        assertThat(held.due(start.plusSeconds(999))).isFalse();
        assertThat(held.run(start.plusSeconds(100)).endsAt()).isEqualTo(start.plusSeconds(106));
    }

    @Test
    void timeCanBeAddedWhileRunningOrHeld() {
        Timer timer = Timer.start(Timer.ANSWER, 10, start);
        assertThat(timer.add(5, start.plusSeconds(2)).endsAt()).isEqualTo(start.plusSeconds(15));
        assertThat(timer.hold(start.plusSeconds(2), false).add(5, start.plusSeconds(50)).remainingMs()).isEqualTo(13_000);
    }
}
