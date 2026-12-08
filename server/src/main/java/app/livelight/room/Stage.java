package app.livelight.room;

import java.util.UUID;

/** Live rooms have one stage, always in classic mode. */
public record Stage(UUID id, String name, int questions, int pointsCorrect, int pointsIncorrect, int pointsPartial) {
}
