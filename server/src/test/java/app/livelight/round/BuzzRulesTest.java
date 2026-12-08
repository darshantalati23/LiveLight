package app.livelight.round;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import app.livelight.participant.Participant;
import app.livelight.round.Attempt.Status;
import app.livelight.shared.RejectionCode;

class BuzzRulesTest {

    private final Participant asha = player(Participant.Status.ACTIVE);
    private final UUID attemptId = UUID.randomUUID();

    @Test
    void anEligiblePressOnAnOpenBuzzerMayCompete() {
        assertThat(press(attempt(Status.ARMED, null), asha, attemptId)).isNull();
    }

    @Test
    void aPressBeforeTheBuzzerOpensIsRefused() {
        assertThat(press(null, asha, null)).isEqualTo(RejectionCode.BUZZER_CLOSED);
    }

    @Test
    void aPressAimedAtAnotherAttemptIsStale() {
        assertThat(press(attempt(Status.ARMED, null), asha, UUID.randomUUID())).isEqualTo(RejectionCode.STALE_ROUND);
        assertThat(press(attempt(Status.ARMED, null), asha, null)).isEqualTo(RejectionCode.STALE_ROUND);
        assertThat(press(null, asha, UUID.randomUUID())).isEqualTo(RejectionCode.STALE_ROUND);
    }

    @Test
    void afterABuzzTheWinnerAndTheOthersGetDifferentAnswers() {
        assertThat(press(attempt(Status.BUZZED, asha.id()), asha, attemptId)).isEqualTo(RejectionCode.ALREADY_DONE);
        assertThat(press(attempt(Status.BUZZED, UUID.randomUUID()), asha, attemptId)).isEqualTo(RejectionCode.BEATEN);
        assertThat(press(attempt(Status.RESOLVED, null), asha, attemptId)).isEqualTo(RejectionCode.BUZZER_CLOSED);
    }

    @Test
    void onlyActivePlayersWhoHaveNotMissedThisQuestionAreEligible() {
        for (var status : Set.of(Participant.Status.PENDING, Participant.Status.SUSPENDED, Participant.Status.REMOVED))
            assertThat(press(attempt(Status.ARMED, null), player(status), attemptId)).isEqualTo(RejectionCode.NOT_ELIGIBLE);
        assertThat(BuzzRules.refusal(false, attempt(Status.ARMED, null), asha, Set.of(asha.id()), attemptId))
                .isEqualTo(RejectionCode.NOT_ELIGIBLE);
    }

    @Test
    void aPausedRoomAcceptsNoPress() {
        assertThat(BuzzRules.refusal(true, attempt(Status.ARMED, null), asha, Set.of(), attemptId)).isEqualTo(RejectionCode.PAUSED);
    }

    private static RejectionCode press(Attempt current, Participant player, UUID aimedAt) {
        return BuzzRules.refusal(false, current, player, Set.of(), aimedAt);
    }

    private static Participant player(Participant.Status status) {
        return new Participant(UUID.randomUUID(), "Asha", status, false, 0);
    }

    private Attempt attempt(Status status, UUID winner) {
        return new Attempt(attemptId, UUID.randomUUID(), 1, false, 1, status, status == Status.RESOLVED ? "VOID" : null, Instant.EPOCH,
                winner == null ? null : new Attempt.Buzz(UUID.randomUUID(), winner, 5, null, null));
    }
}
