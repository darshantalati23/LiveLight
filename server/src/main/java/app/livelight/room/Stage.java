package app.livelight.room;

import java.util.UUID;

public record Stage(UUID id, String name, int questions, int pointsCorrect, int pointsIncorrect, int pointsPartial,
                    int ordinal, Status status, String mode, String teamPolicy, int captureMs, int qualifyCount) {
    public enum Status { UPCOMING, ACTIVE, COMPLETED }
}
