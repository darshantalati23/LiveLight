package app.livelight.round;

import static app.livelight.shared.Sql.time;

import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomEvents.Kind;
import app.livelight.room.RoomStore;
import app.livelight.room.Stage;
import app.livelight.room.Timer;
import app.livelight.round.Attempt.Status;
import app.livelight.scoring.ScoreService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** The running of a competition. Every method expects the room to be locked by the caller. */
@Service
public class RoundService {

    public enum Result { CORRECT, INCORRECT, PARTIAL, VOID }

    private final JdbcClient jdbc;
    private final RoomStore rooms;
    private final RoundStore rounds;
    private final ParticipantService participants;
    private final ScoreService scores;
    private final RoomEvents events;

    RoundService(JdbcClient jdbc, RoomStore rooms, RoundStore rounds, ParticipantService participants,
                 ScoreService scores, RoomEvents events) {
        this.jdbc = jdbc;
        this.rooms = rooms;
        this.rounds = rounds;
        this.participants = participants;
        this.scores = scores;
        this.events = events;
    }

    // ---- Room lifecycle ----

    public void start(Change change) {
        Room room = change.room();
        if (room.status() != Room.Status.LOBBY) throw new Rejection(RejectionCode.ALREADY_DONE, "The competition has already started");
        if (room.currentAttemptId() != null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "End the practice round first");
        if (participants.all(room.id()).stream().noneMatch(Participant::active))
            throw new Rejection(RejectionCode.NO_ELIGIBLE, "Nobody has joined yet");
        jdbc.sql("UPDATE rooms SET status = 'LIVE', started_at = ? WHERE id = ?").param(time(change.now())).param(room.id()).update();
        rooms.saveTimer(room.id(), null);
        events.append(change, Kind.EVENT, "Competition started");
    }

    public void finish(Change change) {
        Room room = change.room();
        requireLive(room);
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.BUZZED) {
            rounds.judge(current.buzz().id(), "VOID", 0, change.now());
            rounds.resolve(current.id(), "VOID");
        } else if (current != null && current.status() == Status.ARMED) {
            rounds.resolve(current.id(), "UNANSWERED");
        }
        jdbc.sql("UPDATE rooms SET status = 'FINISHED', paused = false, scene = 'auto', finished_at = ? WHERE id = ?")
                .param(time(change.now())).param(room.id()).update();
        rooms.saveTimer(room.id(), null);
        events.append(change, Kind.EVENT, "Competition finished");
    }

    public void pause(Change change, boolean paused) {
        Room room = change.room();
        requireLive(room);
        if (room.paused() == paused) throw new Rejection(RejectionCode.ALREADY_DONE);
        jdbc.sql("UPDATE rooms SET paused = ? WHERE id = ?").param(paused).param(room.id()).update();
        Timer timer = room.timer();
        // A timer the host was already holding stays held when play resumes.
        if (timer != null && paused) rooms.saveTimer(room.id(), timer.hold(change.now(), true));
        if (timer != null && !paused && timer.heldByPause()) rooms.saveTimer(room.id(), timer.run(change.now()));
        events.append(change, Kind.EVENT, paused ? "Event paused" : "Event resumed");
    }

    // ---- Buzzer lifecycle ----

    public void arm(Change change, boolean practice) {
        Room room = change.room();
        requireNotPaused(room);
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.ARMED) throw new Rejection(RejectionCode.ALREADY_DONE, "The buzzer is already open");
        if (current != null || (!practice && room.status() != Room.Status.LIVE)) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW);
        requireSomeoneEligible(room, Set.of());
        UUID round = rounds.insertRound(room, rooms.stage(room.id()).id(), practice, change.now());
        open(change, round, 1);
        events.append(change, Kind.ROUND, practice ? "Practice round opened" : "Buzzer opened for question " + room.questionNumber());
    }

    public void close(Change change, UUID attemptId) {
        Attempt current = requireCurrent(change.room(), attemptId, Status.ARMED);
        rounds.resolve(current.id(), "UNANSWERED");
        rooms.saveTimer(change.room().id(), null);
        events.append(change, Kind.ROUND, "Buzzer closed with no answer");
    }

    /** Same question, new attempt. Anyone who answered wrongly sits out. */
    public void reopen(Change change, UUID attemptId) {
        Attempt current = requireCurrent(change.room(), attemptId, Status.RESOLVED);
        if (current.outcome().equals("CORRECT") || current.outcome().equals("PARTIAL"))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "This question has been answered");
        requireSomeoneEligible(change.room(), rounds.excluded(current.roundId()));
        open(change, current.roundId(), current.number() + 1);
        events.append(change, Kind.ROUND, "Question " + current.questionNumber() + " reopened, attempt " + (current.number() + 1));
    }

    public void next(Change change, UUID attemptId) {
        Attempt current = requireCurrent(change.room(), attemptId, Status.RESOLVED);
        int question = current.questionNumber() + (current.practice() ? 0 : 1);
        rounds.leaveAttempt(change.room().id(), question);
        rooms.saveTimer(change.room().id(), null);
        events.append(change, Kind.ROUND, current.practice() ? "Practice round cleared" : "Moved to question " + question);
    }

    public void buzz(Change change, UUID participantId, UUID attemptId) {
        Room room = change.room();
        Participant player = participants.require(room.id(), participantId);
        Attempt current = rounds.current(room);
        Set<UUID> excluded = current == null ? Set.of() : rounds.excluded(current.roundId());
        RejectionCode refusal = BuzzRules.refusal(room.paused(), current, player, excluded, attemptId);
        if (refusal != null) throw new Rejection(refusal);
        if (!rounds.claim(current.id())) throw new Rejection(RejectionCode.BEATEN);

        long offset = change.now().toEpochMilli() - current.openedAt().toEpochMilli();
        rounds.insertBuzz(room.id(), current.id(), player.id(), offset, change.now());
        rooms.saveTimer(room.id(), Timer.start(Timer.ANSWER, room.answerSeconds(), change.now()));
        events.append(change, Kind.BUZZ, player.name() + " buzzed first", player.id(), null);
    }

    /** @param customPoints null to use the stage's points */
    public void judge(Change change, UUID attemptId, Result result, Integer customPoints) {
        Room room = change.room();
        requireNotPaused(room);
        Attempt current = rounds.current(room);
        if (current == null || !current.id().equals(attemptId))
            throw new Rejection(RejectionCode.ALREADY_DONE, "That answer was already settled and the round moved on");
        if (current.buzz() == null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Nobody has buzzed");

        int points = current.practice() ? 0 : points(rooms.stage(room.id()), result, customPoints);
        if (!rounds.judge(current.buzz().id(), result.name(), points, change.now()))
            throw new Rejection(RejectionCode.ALREADY_DONE, "This answer was already marked " + current.buzz().result().toLowerCase());
        rounds.resolve(current.id(), result.name());
        rooms.saveTimer(room.id(), null);

        Participant player = participants.require(room.id(), current.buzz().participantId());
        String word = result.name().toLowerCase();
        String text = player.name() + ": " + word + (points == 0 ? "" : " (" + ScoreService.signed(points) + ")");
        long seq = events.append(change, Kind.JUDGE, text, player.id(), word);
        if (points != 0) scores.recordAnswer(change, seq, player.id(), current.buzz().id(), word, points);
    }

    static int points(Stage stage, Result result, Integer custom) {
        if (result == Result.VOID) return 0;
        if (custom != null) {
            // "Correct, minus 50" is a slip, not a decision.
            if (result == Result.INCORRECT ? custom > 0 : custom < 0)
                throw new Rejection(RejectionCode.INVALID, "The points don’t match the judgement");
            return custom;
        }
        return switch (result) {
            case CORRECT -> stage.pointsCorrect();
            case PARTIAL -> stage.pointsPartial();
            default -> stage.pointsIncorrect();
        };
    }

    // ---- Timer ----

    /** A thinking timer between questions. Opening the buzzer replaces it. */
    public void startTimer(Change change, int seconds) {
        requireNotPaused(change.room());
        if (change.room().currentAttemptId() != null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW);
        saveTimer(change, Timer.start(Timer.QUESTION, seconds, change.now()));
    }

    public void holdTimer(Change change, boolean held) {
        Timer timer = requireTimer(change.room());
        saveTimer(change, held ? timer.hold(change.now(), false) : timer.run(change.now()));
    }

    public void addTime(Change change, int seconds) {
        saveTimer(change, requireTimer(change.room()).add(seconds, change.now()));
    }

    /**
     * Applies a deadline that has passed. Runs before every command and from a
     * sweep, so a late buzz is refused even if the sweep has not come round yet.
     *
     * @return whether anything changed
     */
    public boolean expireTimer(Change change) {
        Room room = change.room();
        if (room.timer() == null || !room.timer().due(change.now())) return false;
        rooms.saveTimer(room.id(), room.timer().expire());
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.ARMED) {
            rounds.resolve(current.id(), "UNANSWERED");
            events.append(change, Kind.ROUND, "Time ran out with no buzz");
        } else {
            // Running out of answering time is only shown; the host still decides.
            events.append(change, Kind.QUIET, "");
        }
        return true;
    }

    // ---- Helpers ----

    private void open(Change change, UUID roundId, int number) {
        rounds.openAttempt(change.room().id(), roundId, number, change.now());
        rooms.saveTimer(change.room().id(), Timer.start(Timer.QUESTION, change.room().questionSeconds(), change.now()));
    }

    private void saveTimer(Change change, Timer timer) {
        rooms.saveTimer(change.room().id(), timer);
        events.append(change, Kind.QUIET, "");
    }

    private static Timer requireTimer(Room room) {
        requireNotPaused(room);
        // A spent timer cannot be revived: the round it was timing may already be closed.
        if (room.timer() == null || (!room.timer().running() && room.timer().remainingMs() == 0))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "No timer is running");
        return room.timer();
    }

    private static void requireLive(Room room) {
        if (room.status() != Room.Status.LIVE) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "The competition has not started");
    }

    private static void requireNotPaused(Room room) {
        if (room.paused()) throw new Rejection(RejectionCode.PAUSED);
    }

    /** The host's screen may be a moment behind, so its commands name the attempt they mean. */
    private Attempt requireCurrent(Room room, UUID attemptId, Status status) {
        requireNotPaused(room);
        Attempt current = rounds.current(room);
        if (current == null || !current.id().equals(attemptId)) throw new Rejection(RejectionCode.STALE_ROUND);
        if (current.status() != status) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW);
        return current;
    }

    private void requireSomeoneEligible(Room room, Set<UUID> excluded) {
        if (participants.all(room.id()).stream().noneMatch(p -> p.active() && !excluded.contains(p.id())))
            throw new Rejection(RejectionCode.NO_ELIGIBLE);
    }
}
