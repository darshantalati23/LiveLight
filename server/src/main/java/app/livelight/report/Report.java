package app.livelight.report;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.livelight.scoring.Standings;

/**
 * Everything counted here comes from stored rows, and practice is never included.
 *
 * Presses that lost were never stored, so a "buzz" below always means an accepted one.
 * `offsetMs` is when the server handled the press, not how fast anyone reacted.
 *
 * @param complete false for events partly played before history recorded its actions
 * @param truncated true if the event was too large and `ledger` or `answers` stop early
 */
public record Report(Event event, Totals totals, List<StageResult> stages, List<Standings.Row> standings, List<Person> people,
                     List<Tally> tallies, List<LedgerLine> ledger, List<Answer> answers, boolean complete, boolean truncated) {

    /** `registered` is everyone who ever asked to join. `competing` is everyone let in and not removed. */
    public record Event(String code, String name, String status, String participation, long createdAt, Long startedAt, Long finishedAt,
                        int registered, int competing) {
    }

    /**
     * @param questionsOpened   questions whose buzzer opened at least once
     * @param questionsAnswered those with at least one answer judged correct, partial, incorrect or passed
     * @param notReached        accepted Ranked presses whose turn never came
     */
    public record Totals(int questionsOpened, int questionsAnswered, int buzzes, int correct, int partial, int incorrect, int passed,
                         int voided, int notReached, int adjustments, int reversals) {
    }

    public record StageResult(UUID id, String name, String mode, String status, int planned, int opened, List<Standings.Row> standings) {
    }

    /** `answered` leaves out voided and passed answers, so it is the fair number to divide `correct` by. */
    public record Counts(int buzzes, int correct, int partial, int incorrect, int passed, int voided, int answered) {
    }

    /** A contestant's answers, overall and by stage. The contestant is the team in a team event. */
    public record Tally(UUID contestantId, Counts all, Map<UUID, Counts> byStage) {
    }

    /** One player's own part, whoever the points went to. `points` are from their answers, after any undo. */
    public record Person(UUID id, String name, String status, String team, Counts counts, long points) {
    }

    public record LedgerLine(long seq, long at, UUID stageId, int question, UUID contestantId, String contestant, String participant,
                             String action, int delta, String note, String by, Long reversesSeq) {
    }

    /** One accepted press. `result` is null if it was never judged. `undone` means its points were taken back later. */
    public record Answer(long at, UUID stageId, int question, int attempt, String mode, int position, String participant, UUID contestantId,
                         String contestant, long offsetMs, String result, Integer points, boolean undone, String judgedBy, String outcome) {
    }
}
