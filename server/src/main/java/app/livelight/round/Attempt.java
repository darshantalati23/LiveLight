package app.livelight.round;

import java.time.Instant;
import java.util.UUID;

/** One opening of the buzzer, together with its round and the accepted buzz, if any. */
public record Attempt(UUID id, UUID roundId, int questionNumber, boolean practice, int number,
                      Status status, String outcome, Instant openedAt, Buzz buzz, String mode, UUID stageId) {

    public Attempt(UUID id, UUID roundId, int questionNumber, boolean practice, int number, Status status, String outcome,
                   Instant openedAt, Buzz buzz) {
        this(id, roundId, questionNumber, practice, number, status, outcome, openedAt, buzz, "classic", null);
    }

    public boolean ranked() { return mode.equals("ranked"); }

    public enum Status { ARMED, CAPTURING, BUZZED, RESOLVED }

    /** `result` is null until the host has judged the answer. */
    public record Buzz(UUID id, UUID participantId, long offsetMs, String result, Integer points, UUID contestantId, int position) {
        public Buzz(UUID id, UUID participantId, long offsetMs, String result, Integer points) {
            this(id, participantId, offsetMs, result, points, participantId, 1);
        }
    }
}
