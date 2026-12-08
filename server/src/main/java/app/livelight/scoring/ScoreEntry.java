package app.livelight.scoring;

import java.time.Instant;
import java.util.UUID;

public record ScoreEntry(UUID id, long seq, UUID participantId, int question, String action, int delta, String note,
                         UUID reversesId, Instant at) {
}
