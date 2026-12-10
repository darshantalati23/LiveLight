package app.livelight.command;

import static app.livelight.shared.Sql.time;
import static java.util.Map.entry;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.live.RoomPublisher;
import app.livelight.participant.DisplayName;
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
import app.livelight.round.RoundService;
import app.livelight.scoring.ScoreService;
import app.livelight.session.Permission;
import app.livelight.session.Secrets;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Metrics;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * The one path every live command takes: lock the room, check the session, look
 * for an earlier answer, apply the rules, remember the answer, commit, publish.
 */
@Service
public class CommandGateway {

    private static final Logger log = LoggerFactory.getLogger(CommandGateway.class);

    // What each role may send. Anything not listed is refused.
    private static final Set<String> PLAYER_COMMANDS = Set.of("buzz", "ready", "team.select");
    private static final Set<String> HOST_ONLY = Set.of("event.finish");
    /** Commands a co-host may send with the right permission. The host may send them all. */
    private static final Map<String, Permission> ORGANISER_COMMANDS = Map.ofEntries(
            entry("event.start", Permission.ROUNDS), entry("event.pause", Permission.ROUNDS),
            entry("round.arm", Permission.ROUNDS), entry("round.close", Permission.ROUNDS),
            entry("round.reopen", Permission.ROUNDS), entry("round.next", Permission.ROUNDS),
            entry("timer.start", Permission.ROUNDS), entry("timer.hold", Permission.ROUNDS), entry("timer.add", Permission.ROUNDS),
            entry("judge", Permission.ADJUDICATE),
            entry("score.adjust", Permission.AWARD), entry("score.undo", Permission.CORRECT),
            entry("entries.lock", Permission.PARTICIPANTS), entry("participant.status", Permission.PARTICIPANTS),
            entry("participant.rename", Permission.PARTICIPANTS),
            entry("team.save", Permission.TEAMS), entry("team.remove", Permission.TEAMS), entry("team.assign", Permission.TEAMS),
            entry("team.captain", Permission.TEAMS), entry("team.player", Permission.TEAMS),
            entry("stage.save", Permission.SETTINGS), entry("stage.complete", Permission.SETTINGS), entry("stage.advance", Permission.SETTINGS),
            entry("display.set", Permission.DISPLAY));
    private static final Set<String> AUDITED = Set.of("score.adjust", "score.undo");
    private static final Set<String> ALLOWED_AFTER_FINISH = Set.of("score.adjust", "score.undo", "display.set");
    private static final Set<String> SCENES = Set.of("auto", "welcome", "join", "lobby", "stage", "leaderboard",
            "intermission", "hidden", "podium", "completed");

    /**
     * Where commands for one room wait their turn, in order of arrival, before taking a
     * database connection. Without it, ten players waiting for one room's row lock would
     * hold every connection and stall all the other rooms. This only protects the pool:
     * correctness comes from the row lock. Rooms share 256 queues by hash.
     */
    private final ReentrantLock[] queues = new ReentrantLock[256];

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final RoomStore rooms;
    private final RoomEvents events;
    private final SessionService sessions;
    private final ParticipantService participants;
    private final RoundService rounds;
    private final ScoreService scores;
    private final RoomPublisher publisher;
    private final TeamService teams;
    private final StageService stages;
    private final AuditLog audit;
    private final MeterRegistry meters;
    private final Timer admission;
    private final Timer lockWait;
    private final Timer transactionTime;
    private final Timer timerLateness;
    /** Registered at start with 0, so an alert's increase() sees even the first unexpected failure. */
    private final Counter errors;

    CommandGateway(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, RoomStore rooms, RoomEvents events,
                   SessionService sessions, ParticipantService participants, RoundService rounds, ScoreService scores,
                   RoomPublisher publisher, TeamService teams, StageService stages, AuditLog audit, MeterRegistry meters) {
        this.meters = meters;
        this.admission = Timer.builder("livelight.command.admission").description("Waiting in this replica's queue for the room, before taking a connection")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.lockWait = Timer.builder("livelight.room.lock.wait").description("Waiting for the room's row lock in PostgreSQL")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.errors = Counter.builder("livelight.command.errors").description("Commands that failed unexpectedly (outcome error)").register(meters);
        this.transactionTime = Timer.builder("livelight.command.transaction")
                .description("Connection, room lock, rules and commit for one command")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.timerLateness = Timer.builder("livelight.timer.expiry.delay").description("How long after its deadline a timer was expired")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.rooms = rooms;
        this.events = events;
        this.sessions = sessions;
        this.participants = participants;
        this.rounds = rounds;
        this.scores = scores;
        this.publisher = publisher;
        this.teams = teams;
        this.stages = stages;
        this.audit = audit;
        for (int i = 0; i < queues.length; i++) queues[i] = new ReentrantLock(true);
    }

    public CommandResult execute(Session session, Command command) {
        boolean known = session.organiser() ? ORGANISER_COMMANDS.containsKey(command.type())
                || (session.role() == Session.Role.HOST && HOST_ONLY.contains(command.type())) : PLAYER_COMMANDS.contains(command.type());
        if (!known) return CommandResult.refused(RejectionCode.UNAUTHORIZED);
        long received = System.nanoTime();
        // Lets every log line written for this command be found again; ids only, never the payload.
        MDC.put("room", session.roomId().toString());
        MDC.put("cmd", command.id().toString());
        String outcome = "error";
        ReentrantLock queue = queues[Math.floorMod(session.roomId().hashCode(), queues.length)];
        queue.lock();
        long admitted = System.nanoTime();
        admission.record(admitted - received, TimeUnit.NANOSECONDS);
        try {
            CommandResult result = transaction.execute(tx -> handle(tx, session, command));
            outcome = result.duplicate() ? "duplicate" : result.accepted() ? "accepted" : "rejected";
            if (!result.accepted() && result.rejection() != null) rejected(result.rejection());
            return result;
        } catch (Rejection e) {
            outcome = "rejected";
            rejected(e.code);
            return new CommandResult(e.code, e.detail, false, 0);
        } catch (DataAccessException | TransactionException e) {
            // Usually nothing was saved, but a connection lost during COMMIT leaves it
            // unknown. The snapshot published below shows the client what is true, and a
            // retry with the same command id returns the first result if there was one.
            log.error("Command {} failed", command.type(), e);
            publisher.publish(session.roomId());
            return CommandResult.refused(RejectionCode.SERVICE_UNAVAILABLE);
        } finally {
            queue.unlock();
            long done = System.nanoTime();
            transactionTime.record(done - admitted, TimeUnit.NANOSECONDS);
            if (outcome.equals("error")) errors.increment();
            // Server processing only: the network both ways and the client's own work are not in it.
            Timer.builder("livelight.command").description("From a command reaching the server to its result, admission and commit included")
                    .tags("type", command.type(), "role", session.role().name().toLowerCase(), "outcome", outcome)
                    .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters).record(done - received, TimeUnit.NANOSECONDS);
            MDC.remove("room");
            MDC.remove("cmd");
        }
    }

    /** Expected business refusals (a late press, a stale round) by code: a bounded enum, never an id. */
    private void rejected(RejectionCode code) {
        meters.counter("livelight.command.rejected", "code", code.name()).increment();
    }

    private CommandResult handle(TransactionStatus tx, Session connected, Command command) {
        long locking = System.nanoTime();
        Room room = rooms.lock(connected.roomId());
        lockWait.record(System.nanoTime() - locking, TimeUnit.NANOSECONDS);
        long versionBefore = room.version();
        // Read the clock only now: while we waited for the lock, time passed. It is the
        // database's time on every replica (DatabaseClock), so deadlines do not depend on
        // which replica took the command. SQL's now() would be the earlier transaction start.
        Instant now = clock.instant();
        // The connection may be hours old. Access and permissions are whatever the database says now.
        Session session = sessions.refresh(connected).orElseThrow(() -> new Rejection(RejectionCode.UNAUTHORIZED,
                connected.organiser() ? "Your current session no longer has access to this competition" : null));

        String requestHash = Secrets.sha256(command.type() + "|" + command.attemptId() + "|" + command.payload());
        CommandResult earlier = earlierAnswer(session, command.id(), requestHash);
        if (earlier != null) return earlier;
        requirePermission(session, command);

        // A suspended room is frozen, timers included.
        if (!room.suspended() && rounds.expireTimer(new Change(room, now, "Timer", "timer.expired"))) room = rooms.get(room.id());

        // A rejection undoes only what the command itself did. The expired timer
        // above and the remembered answer below are still committed.
        Object beforeCommand = tx.createSavepoint();
        RejectionCode rejection = null;
        String detail = null;
        try {
            if (room.suspended()) throw new Rejection(RejectionCode.SUSPENDED);
            if (room.finished() && !ALLOWED_AFTER_FINISH.contains(command.type())) throw new Rejection(RejectionCode.FINISHED);
            apply(new Change(room, now, command.id(), session.name(), session.organiser() ? session.auditId() : null, command.type()), session, command);
            if (AUDITED.contains(command.type()))
                audit.record(session.auditId(), session.name(), command.type(), room.code(), "Question " + room.questionNumber());
        } catch (Rejection e) {
            tx.rollbackToSavepoint(beforeCommand);
            rejection = e.code;
            detail = e.detail;
        }
        long version = rooms.get(room.id()).version();
        // Nothing changed for a refused press, so fifty losers do not cause fifty broadcasts.
        if (version != versionBefore) publisher.publishAfterCommit(room.id());
        jdbc.sql("""
                INSERT INTO processed_commands (room_id, actor, command_id, request_hash, rejection, detail, room_version, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(room.id()).param(session.actor()).param(command.id()).param(requestHash)
                .param(rejection == null ? null : rejection.name()).param(detail).param(version).param(time(now)).update();
        return new CommandResult(rejection, detail, false, version);
    }

    private static void requirePermission(Session session, Command command) {
        if (session.role() != Session.Role.COHOST) return;
        // Fixing an earlier score is a different job from handing out a bonus. Read exactly as ScoreService reads it.
        boolean correction = command.type().equals("score.adjust") && command.text("action", 20).equals("correction");
        Permission needed = correction ? Permission.CORRECT : ORGANISER_COMMANDS.get(command.type());
        if (!session.may(needed)) throw new Rejection(RejectionCode.FORBIDDEN, "You don’t have permission to " + needed.meaning);
    }

    private CommandResult earlierAnswer(Session session, UUID commandId, String requestHash) {
        return jdbc.sql("SELECT * FROM processed_commands WHERE room_id = ? AND actor = ? AND command_id = ?")
                .param(session.roomId()).param(session.actor()).param(commandId)
                .query((rs, i) -> {
                    if (!rs.getString("request_hash").equals(requestHash))
                        return new CommandResult(RejectionCode.COMMAND_ID_CONFLICT, null, false, rs.getLong("room_version"));
                    String rejection = rs.getString("rejection");
                    return new CommandResult(rejection == null ? null : RejectionCode.valueOf(rejection),
                            rs.getString("detail"), true, rs.getLong("room_version"));
                }).optional().orElse(null);
    }

    private void apply(Change change, Session session, Command c) {
        switch (c.type()) {
            // The player is always the session's own; the message cannot name one.
            case "buzz" -> rounds.buzz(change, session.participantId(), c.attemptId());
            case "ready" -> participants.setReady(change, session.participantId(), c.flag("ready"));
            case "team.select" -> teams.assign(change, session.participantId(), c.uuid("teamId"), true);
            case "team.save" -> teams.save(change, optionalId(c, "teamId"), DisplayName.of(c.text("name", 100)));
            case "team.remove" -> teams.remove(change, c.uuid("teamId"));
            case "team.assign" -> {
                UUID teamId = optionalId(c, "teamId");
                List<UUID> ids = c.has("participantIds") ? c.uuids("participantIds") : List.of(c.uuid("participantId"));
                teams.assignAll(change, ids, teamId);
            }
            case "team.captain", "team.player" -> teams.designate(change, c.uuid("teamId"), optionalId(c, "participantId"), c.type().equals("team.captain"));
            case "stage.save" -> stages.save(change, optionalId(c, "stageId"), new StageService.Rules(
                    c.text("name", 60), c.text("mode", 20), c.text("teamPolicy", 20), c.number("questions", 1, 100),
                    c.number("correct", 0, 10_000), c.number("incorrect", -10_000, 0), c.number("partial", 0, 10_000),
                    c.number("captureMs", 100, 5_000), c.number("qualifyCount", 0, 500)));
            case "stage.complete" -> stages.complete(change, c.uuid("stageId"));
            case "stage.advance" -> stages.advance(change, c.uuid("stageId"), c.uuid("nextStageId"), c.uuids("contestantIds"));

            case "event.start" -> rounds.start(change);
            case "event.finish" -> rounds.finish(change);
            case "event.pause" -> rounds.pause(change, c.flag("paused"));
            case "round.arm" -> rounds.arm(change, c.flag("practice"), optionalId(c, "stageId"));
            case "round.close" -> rounds.close(change, c.attemptId());
            case "round.reopen" -> rounds.reopen(change, c.attemptId());
            case "round.next" -> rounds.next(change, c.attemptId());
            case "judge" -> rounds.judge(change, c.attemptId(), c.choice("result", RoundService.Result.class),
                    c.has("points") ? c.number("points", -10_000, 10_000) : null, optionalId(c, "buzzId"));
            case "timer.start", "timer.hold", "timer.add" -> {
                var stage = rooms.stage(change.room().id());
                UUID stageId = optionalId(c, "stageId");
                if (((stageId != null || stage.ordinal() > 1) && !stage.id().equals(stageId))
                        || ((stageId != null || c.attemptId() != null) && !Objects.equals(change.room().currentAttemptId(), c.attemptId())))
                    throw new Rejection(RejectionCode.STALE_ROUND, "The timer belongs to a different question or stage");
                if (stage.status() == Stage.Status.COMPLETED)
                    throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "The stage is complete");
                if (c.type().equals("timer.start")) rounds.startTimer(change, c.number("seconds", 1, 600));
                else if (c.type().equals("timer.hold")) rounds.holdTimer(change, c.flag("held"), optionalId(c, "buzzId"));
                else rounds.addTime(change, c.number("seconds", 1, 600), optionalId(c, "buzzId"));
            }
            case "score.adjust" -> scores.adjust(change, c.uuid(c.has("contestantId") ? "contestantId" : "participantId"),
                    optionalId(c, "stageId"), c.number("delta", -10_000, 10_000), c.text("action", 20), c.text("note", 80));
            case "score.undo" -> scores.undo(change, c.uuid("entryId"));
            case "participant.status" -> {
                Participant.Status status = c.choice("status", Participant.Status.class);
                if (status == Participant.Status.PENDING) throw new Rejection(RejectionCode.INVALID);
                participants.setStatus(change, c.uuids("ids"), status);
            }
            case "participant.rename" -> participants.rename(change, c.uuid("participantId"), DisplayName.of(c.text("name", 100)));
            case "entries.lock" -> {
                boolean locked = c.flag("locked");
                jdbc.sql("UPDATE rooms SET locked = ? WHERE id = ?").param(locked).param(change.room().id()).update();
                events.append(change, Kind.EVENT, locked ? "Entries locked" : "Entries unlocked");
            }
            case "display.set" -> setDisplay(change, c);
            default -> throw new IllegalStateException("No handler for " + c.type());
        }
    }

    private static UUID optionalId(Command c, String key) {
        return c.has(key) ? c.uuid(key) : null;
    }

    private void setDisplay(Change change, Command c) {
        Room room = change.room();
        String scene = c.has("scene") ? c.text("scene", 20) : room.scene();
        if (!SCENES.contains(scene)) throw new Rejection(RejectionCode.INVALID, "There is no such scene");
        jdbc.sql("UPDATE rooms SET scene = ?, announcement = ?, hide_scores = ? WHERE id = ?")
                .param(scene)
                .param(c.has("announcement") ? c.text("announcement", 60) : room.announcement())
                .param(c.has("hideScores") ? c.flag("hideScores") : room.hideScores())
                .param(room.id()).update();
        events.append(change, Kind.QUIET, "");
    }

    /**
     * Closes rounds whose time is up, with no browser involved. Deadlines are in
     * the database, so this also catches up after a restart.
     *
     * Every replica runs this. A timer still expires once: whoever takes the room lock
     * first applies it, and anyone after finds it already done (expireTimer checks under
     * the lock). A room that is locked right now is skipped rather than waited for: the
     * command holding it expires the timer itself, and otherwise the next sweep does.
     */
    @Scheduled(fixedDelay = 250)
    void sweepTimers() {
        for (UUID roomId : jdbc.sql("SELECT id FROM rooms WHERE timer_ends_at <= ? AND NOT suspended").param(time(clock.instant())).query(UUID.class).list()) {
            try {
                transaction.executeWithoutResult(tx -> rooms.lockIfFree(roomId).ifPresent(room -> {
                    // Read the clock only now that the room is ours, as commands do.
                    Instant now = clock.instant();
                    Instant deadline = room.timer() == null ? null : room.timer().endsAt();
                    if (!room.suspended() && rounds.expireTimer(new Change(room, now, "Timer", "timer.expired"))) {
                        publisher.publishAfterCommit(roomId);
                        if (deadline != null) timerLateness.record(java.time.Duration.between(deadline, now));
                    }
                }));
            } catch (RuntimeException e) {
                // One broken room must not stop the timers of the others. Tried again next sweep.
                log.error("Could not expire the timer of room {}", roomId, e);
            }
        }
    }
}
