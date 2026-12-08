package app.livelight.room;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Everything needed to create a room. Also what a template stores and what duplicating
 * an event reads back, so a copy can only ever contain these fields.
 * A passcode of at most 24 characters always fits bcrypt's 72 bytes.
 */
public record RoomSetup(
        @NotBlank @Size(max = 60) @Pattern(regexp = PLAIN_TEXT) String name,
        @Min(2) @Max(500) int capacity, boolean lateJoin, boolean requireApproval,
        @NotNull @Size(max = 24) @Pattern(regexp = PLAIN_TEXT) String passcode,
        @NotNull @Pattern(regexp = "live|between-rounds|hidden") String leaderboard, boolean spectators,
        @Min(0) @Max(600) int questionSeconds, @Min(0) @Max(600) int answerSeconds,
        @Min(1) @Max(100) int questions, @NotNull @Valid Scoring scoring,
        @Pattern(regexp = "individual|team") String participation, Boolean selfSelectTeams,
        @Size(max = 20) List<@NotNull @Valid StageSetup> stages,
        @Size(max = 500) List<@NotBlank @Size(max = 48) @Pattern(regexp = PLAIN_TEXT) String> teamNames) {

    // Team names: DisplayName allows 24 characters, and an emoji counts as two here.

    /** A control character in a name would be a mistake at best, and PostgreSQL rejects NUL outright. */
    static final String PLAIN_TEXT = "\\P{Cntrl}*";

    public record Scoring(@Min(0) @Max(10_000) int correct, @Min(-10_000) @Max(0) int incorrect, @Min(0) @Max(10_000) int partial) {
    }

    public record StageSetup(
            @NotBlank @Size(max = 60) @Pattern(regexp = PLAIN_TEXT) String name,
            @NotNull @Pattern(regexp = "classic|ranked|rebound") String mode,
            @NotNull @Pattern(regexp = "any|captain|selected") String teamPolicy,
            @Min(1) @Max(100) int questions, @NotNull @Valid Scoring scoring,
            @Min(100) @Max(5000) int captureMs, @Min(0) @Max(500) int qualifyCount) {
    }

    public RoomSetup withoutPasscode() {
        return new RoomSetup(name, capacity, lateJoin, requireApproval, "", leaderboard, spectators, questionSeconds, answerSeconds,
                questions, scoring, participation, selfSelectTeams, stages, teamNames);
    }

    /** The setup of an existing room. Its passcode is unknown: only the hash was kept. */
    static RoomSetup of(Room r, List<Stage> stages, List<String> teamNames) {
        List<StageSetup> setups = stages.stream().map(s -> new StageSetup(s.name(), s.mode(), s.teamPolicy(), s.questions(),
                new Scoring(s.pointsCorrect(), s.pointsIncorrect(), s.pointsPartial()), s.captureMs(), s.qualifyCount())).toList();
        return new RoomSetup(r.name(), r.capacity(), r.lateJoin(), r.requireApproval(), "", r.leaderboard(), r.spectators(),
                r.questionSeconds(), r.answerSeconds(), setups.getFirst().questions(), setups.getFirst().scoring(),
                r.participation(), r.selfSelectTeams(), setups, teamNames);
    }
}
