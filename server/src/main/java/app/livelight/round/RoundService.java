package app.livelight.round;

import static app.livelight.shared.Sql.time;

import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomEvents.Kind;
import app.livelight.room.RoomStore;
import app.livelight.room.Stage;
import app.livelight.room.StageService;
import app.livelight.room.Timer;
import app.livelight.round.Attempt.Status;
import app.livelight.scoring.ScoreService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** The running of a competition. Every method expects the room to be locked by the caller. */
@Service
public class RoundService {

    public enum Result { CORRECT, INCORRECT, PARTIAL, VOID, PASS }

    private final JdbcClient jdbc;
    private final RoomStore rooms;
    private final RoundStore rounds;
    private final ParticipantService participants;
    private final ScoreService scores;
    private final RoomEvents events;
    private final TeamService teams;
    private final StageService stages;

    RoundService(JdbcClient jdbc, RoomStore rooms, RoundStore rounds, ParticipantService participants,
                 ScoreService scores, RoomEvents events, TeamService teams, StageService stages) {
        this.jdbc = jdbc;
        this.rooms = rooms;
        this.rounds = rounds;
        this.participants = participants;
        this.scores = scores;
        this.events = events;
        this.teams = teams;
        this.stages = stages;
    }

    // ---- Room lifecycle ----

    public void start(Change change) {
        Room room = change.room();
        if (room.status() != Room.Status.LOBBY) throw new Rejection(RejectionCode.ALREADY_DONE, "The competition has already started");
        if (room.currentAttemptId() != null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "End the practice round first");
        Stage stage = rooms.stage(room.id());
        requireSomeoneEligible(room, stage, Set.of());
        stages.activate(stage.id());
        jdbc.sql("UPDATE rooms SET status = 'LIVE', started_at = ? WHERE id = ?").param(time(change.now())).param(room.id()).update();
        rooms.saveTimer(room.id(), null);
        events.append(change, Kind.EVENT, "Competition started");
    }

    public void finish(Change change) {
        Room room = change.room();
        requireLive(room);
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.BUZZED) {
            rounds.judge(current.buzz().id(), "VOID", 0, change.now(), change.hostAuditId());
            rounds.resolve(current.id(), "VOID");
        } else if (current != null && current.status() == Status.CAPTURING) {
            rounds.resolve(current.id(), "VOID");
        } else if (current != null && current.status() == Status.ARMED) {
            rounds.resolve(current.id(), "UNANSWERED");
        }
        stages.markCompleted(room, rooms.stage(room.id()));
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

    public void arm(Change change, boolean practice, UUID stageId) {
        Room room = change.room();
        requireNotPaused(room);
        Stage stage = rooms.stage(room.id());
        if ((stageId != null || stage.ordinal() > 1) && !stage.id().equals(stageId))
            throw new Rejection(RejectionCode.STALE_ROUND, "The active stage changed");
        if (stage.status() == Stage.Status.COMPLETED)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Advance to the next stage first");
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.ARMED) throw new Rejection(RejectionCode.ALREADY_DONE, "The buzzer is already open");
        if (current != null || (!practice && room.status() != Room.Status.LIVE)) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW);
        requireSomeoneEligible(room, stage, Set.of());
        UUID round = rounds.insertRound(room, stage.id(), practice, change.now());
        open(change, round, 1, stage.mode());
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
        Stage stage = rooms.stage(change.room().id());
        if (current.ranked() || stage.status() == Stage.Status.COMPLETED)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "This question cannot be reopened");
        if (current.outcome().equals("CORRECT") || current.outcome().equals("PARTIAL"))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "This question has been answered");
        requireSomeoneEligible(change.room(), stage, rounds.excluded(current.roundId()));
        open(change, current.roundId(), current.number() + 1, current.mode());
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
        RejectionCode refusal = BuzzRules.refusal(room.paused(), current, player, Set.of(), attemptId);
        UUID contestant = TeamService.contestant(room, player);
        if (refusal == RejectionCode.BEATEN && contestant != null) {
            if (contestant.equals(current.buzz().contestantId())
                    || (current.ranked() && rounds.queue(current.id()).stream().anyMatch(b -> contestant.equals(b.contestantId()))))
                throw new Rejection(RejectionCode.ALREADY_DONE, "Your contestant has already buzzed");
        }
        if (refusal != null) throw new Rejection(refusal);
        Stage stage = rooms.stage(room.id());
        var excluded = rounds.excluded(current.roundId());
        String blocked = TeamService.blocked(room, stage, player, teams.all(room.id()), stages.eligible(stage), excluded);
        if (blocked != null) throw new Rejection(RejectionCode.NOT_ELIGIBLE, blocked);

        long offset = change.now().toEpochMilli() - current.openedAt().toEpochMilli();
        if (current.ranked()) {
            // The locked room serializes appends, and the database rejects repeated contestants or positions.
            var queue = rounds.queue(current.id());
            if (queue.stream().anyMatch(b -> contestant.equals(b.contestantId())))
                throw new Rejection(RejectionCode.ALREADY_DONE, room.teamPlay() ? "Your team has already buzzed" : "You have already buzzed");
            int position = queue.size() + 1;
            rounds.insertBuzz(room.id(), current.id(), player.id(), contestant, offset, change.now(), current.mode(), position);
            if (position == 1) {
                rounds.startCapture(current.id());
                long ms = stage.captureMs();
                rooms.saveTimer(room.id(), new Timer("capture", ms, ms, change.now().plusMillis(ms), false));
            }
            events.append(change, Kind.BUZZ, player.name() + " entered the queue at " + position, player.id(), null);
        } else {
            if (!rounds.claim(current.id())) throw new Rejection(RejectionCode.BEATEN);
            rounds.insertBuzz(room.id(), current.id(), player.id(), contestant, offset, change.now(), current.mode(), 1);
            answerTimer(change);
            events.append(change, Kind.BUZZ, player.name() + " buzzed first", player.id(), null);
        }
    }

    /** @param customPoints null to use the stage's points */
    public void judge(Change change, UUID attemptId, Result result, Integer customPoints, UUID buzzId) {
        Room room = change.room();
        requireNotPaused(room);
        Attempt current = rounds.current(room);
        if (current == null || !current.id().equals(attemptId))
            throw new Rejection(RejectionCode.ALREADY_DONE, "That answer was already settled and the round moved on");
        if (current.status() == Status.CAPTURING)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Wait for the capture window to close");
        if (current.buzz() == null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Nobody has buzzed");
        if (current.status() == Status.RESOLVED && current.buzz().result() != null)
            throw new Rejection(RejectionCode.ALREADY_DONE, rounds.judgedBy(current.buzz().id(), change.hostAuditId())
                    ? "You have already scored this answer" : "Another organizer has already scored this answer");
        if (current.status() == Status.RESOLVED || ((current.ranked() || buzzId != null) && !current.buzz().id().equals(buzzId)))
            throw new Rejection(RejectionCode.ALREADY_DONE, "That answer opportunity is no longer active");

        Stage stage = rooms.stage(room.id());
        int points = current.practice() ? 0 : points(stage, result, customPoints);
        if (!rounds.judge(current.buzz().id(), result.name(), points, change.now(), change.hostAuditId()))
            throw new Rejection(RejectionCode.ALREADY_DONE);
        if (current.ranked() && (result == Result.INCORRECT || result == Result.PASS)) {
            if (!advanceQueue(change, current, current.buzz().position())) rounds.resolve(current.id(), "EXHAUSTED");
        } else {
            rounds.resolve(current.id(), result.name());
            rooms.saveTimer(room.id(), null);
        }

        Participant player = participants.require(room.id(), current.buzz().participantId());
        String word = result.name().toLowerCase();
        String text = player.name() + ": " + word + (points == 0 ? "" : " (" + ScoreService.signed(points) + ")");
        long seq = events.append(change, Kind.JUDGE, text, player.id(), word);
        if (points != 0) scores.recordAnswer(change, seq, current, word, points);
    }

    static int points(Stage stage, Result result, Integer custom) {
        if (result == Result.VOID || result == Result.PASS) return 0;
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

    public void holdTimer(Change change, boolean held, UUID buzzId) {
        Timer timer = requireTimer(change.room(), buzzId);
        saveTimer(change, held ? timer.hold(change.now(), false) : timer.run(change.now()));
    }

    public void addTime(Change change, int seconds, UUID buzzId) {
        saveTimer(change, requireTimer(change.room(), buzzId).add(seconds, change.now()));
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
        Attempt current = rounds.current(room);
        if (current != null && current.status() == Status.CAPTURING) {
            boolean answering = advanceQueue(change, current, 0);
            if (!answering) rounds.resolve(current.id(), "EXHAUSTED");
            events.append(change, Kind.ROUND, answering ? "Capture closed; the first eligible contestant may answer" : "No eligible contestant in the queue");
            return true;
        }
        rooms.saveTimer(room.id(), room.timer().expire());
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

    private void open(Change change, UUID roundId, int number, String mode) {
        rounds.openAttempt(change.room().id(), roundId, number, change.now(), mode);
        rooms.saveTimer(change.room().id(), Timer.start(Timer.QUESTION, change.room().questionSeconds(), change.now()));
    }

    private void saveTimer(Change change, Timer timer) {
        rooms.saveTimer(change.room().id(), timer);
        events.append(change, Kind.QUIET, "");
    }

    private Timer requireTimer(Room room, UUID buzzId) {
        requireNotPaused(room);
        // A spent timer cannot be revived: the round it was timing may already be closed.
        if (room.timer() == null || (!room.timer().running() && room.timer().remainingMs() == 0))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "No timer is running");
        if (room.timer().kind().equals("capture"))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "The capture window is set by the stage rules");
        if (Timer.ANSWER.equals(room.timer().kind())) {
            Attempt attempt = rounds.current(room);
            if (attempt != null && attempt.ranked() && !attempt.buzz().id().equals(buzzId))
                throw new Rejection(RejectionCode.STALE_ROUND, "The timer belongs to a different answer");
        }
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

    private void requireSomeoneEligible(Room room, Stage stage, Set<UUID> excluded) {
        var teamList = teams.all(room.id());
        var eligible = stages.eligible(stage);
        if (participants.all(room.id()).stream().noneMatch(p -> TeamService.blocked(room, stage, p, teamList, eligible, excluded) == null))
            throw new Rejection(RejectionCode.NO_ELIGIBLE, "No eligible contestants can buzz");
    }

    private boolean advanceQueue(Change change, Attempt attempt, int afterPosition) {
        var active = participants.all(change.room().id()).stream().filter(Participant::active).map(Participant::id)
                .collect(java.util.stream.Collectors.toSet());
        var next = rounds.queue(attempt.id()).stream()
                .filter(b -> b.position() > afterPosition && active.contains(b.participantId())).findFirst();
        if (next.isEmpty()) {
            rooms.saveTimer(change.room().id(), null);
            return false;
        }
        rounds.answer(attempt.id(), next.get().position());
        answerTimer(change);
        return true;
    }

    private void answerTimer(Change change) {
        rooms.saveTimer(change.room().id(), Timer.start(Timer.ANSWER, change.room().answerSeconds(), change.now()));
    }
}
