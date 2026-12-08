package app.livelight.round;

import java.time.Instant;
import java.util.UUID;

/** One opening of the buzzer, together with its round and the accepted buzz, if any. */
public record Attempt(UUID id, UUID roundId, int questionNumber, boolean practice, int number,
                      Status status, String outcome, Instant openedAt, Buzz buzz) {

    public enum Status { ARMED, BUZZED, RESOLVED }

    /** `result` is null until the host has judged the answer. */
    public record Buzz(UUID id, UUID participantId, long offsetMs, String result, Integer points) {
    }
}
