package app.livelight.room;

import java.time.Instant;
import java.util.UUID;

/** One row of `rooms`. Never sent to a client; see `live/Views`. */
public record Room(
        UUID id, String code, String name, Status status, boolean paused, boolean suspended, boolean locked,
        long version, int questionNumber, UUID currentAttemptId,
        int capacity, boolean lateJoin, boolean requireApproval, String passcodeHash, String leaderboard,
        boolean spectators, int questionSeconds, int answerSeconds, String recoveryKeyHash,
        String scene, String announcement, boolean hideScores, Timer timer,
        Instant createdAt, Instant startedAt, Instant finishedAt, String participation, boolean selfSelectTeams,
        UUID ownerId) {

    public enum Status { LOBBY, LIVE, FINISHED }

    public boolean finished() {
        return status == Status.FINISHED;
    }

    public boolean entriesOpen() {
        return !locked && !finished() && (status == Status.LOBBY || (lateJoin && !teamPlay()));
    }

    public boolean teamPlay() { return participation.equals("team"); }
}
