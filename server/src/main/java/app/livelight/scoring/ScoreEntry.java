package app.livelight.scoring;

import java.time.Instant;
import java.util.UUID;

public record ScoreEntry(UUID id, long seq, UUID participantId, int question, String action, int delta, String note,
                         UUID reversesId, Instant at, UUID contestantId, UUID stageId, UUID roundId, UUID buzzId, UUID recordedBy) {
    public ScoreEntry(UUID id, long seq, UUID participantId, int question, String action, int delta, String note,
                      UUID reversesId, Instant at) {
        this(id, seq, participantId, question, action, delta, note, reversesId, at, participantId, null, null, null, null);
    }
}
