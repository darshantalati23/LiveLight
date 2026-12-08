package app.livelight.round;

import java.util.Set;
import java.util.UUID;

import app.livelight.participant.Participant;
import app.livelight.shared.RejectionCode;

/** Decides whether a press may compete. Pure, so every case is a plain unit test. */
final class BuzzRules {

    private BuzzRules() {
    }

    /**
     * @param current  the room's current attempt, or null if the buzzer is not in use
     * @param excluded players who already answered this question wrongly
     * @param aimedAt  the attempt the player's screen was showing
     * @return why the press is refused, or null if it may compete
     */
    static RejectionCode refusal(boolean paused, Attempt current, Participant player, Set<UUID> excluded, UUID aimedAt) {
        if (!player.active()) return RejectionCode.NOT_ELIGIBLE;
        if (paused) return RejectionCode.PAUSED;
        if (current == null && aimedAt == null) return RejectionCode.BUZZER_CLOSED;
        // A press that was meant for an earlier opening must never count for this one.
        if (current == null || !current.id().equals(aimedAt)) return RejectionCode.STALE_ROUND;
        return switch (current.status()) {
            case RESOLVED -> RejectionCode.BUZZER_CLOSED;
            case BUZZED -> current.buzz().participantId().equals(player.id()) ? RejectionCode.ALREADY_DONE : RejectionCode.BEATEN;
            case ARMED, CAPTURING -> excluded.contains(player.id()) ? RejectionCode.NOT_ELIGIBLE : null;
        };
    }
}
