package app.livelight.live;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import app.livelight.participant.Participant;
import app.livelight.participant.Participant.Status;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.Stage;
import app.livelight.room.Timer;
import app.livelight.round.Attempt;
import app.livelight.scoring.ScoreEntry;
import app.livelight.scoring.Standings;

/**
 * What each role is sent. Clients only ever receive these records, never database
 * rows, so a new column cannot leak by accident. Hidden scores are left out
 * here rather than hidden on screen.
 */
public final class Views {

    /** One consistent read of everything the views need. */
    public record Snapshot(Room room, Stage stage, Attempt attempt, Set<UUID> excluded, List<Participant> participants,
                           List<ScoreEntry> scores, List<RoomEvents.Event> events) {
    }

    /** Who is connected right now. Lives in memory, not in the database. */
    public record Presence(boolean hostHere, Set<UUID> players) {
    }

    public record BuzzView(UUID participantId, String name, long offsetMs, String state, Integer points) {
    }

    public record RoundView(UUID id, int question, int attempt, boolean practice, String outcome, Long openedAt,
                            List<UUID> excluded, BuzzView buzz) {
    }

    public record TimerView(String kind, long totalMs, long remainingMs, Long endsAt) {
    }

    public record DisplayView(String scene, String announcement, boolean hideScores) {
    }

    /** The part every role shares. `standings` is null while scores are hidden. */
    public record Game(String code, String name, String status, String phase, boolean paused, boolean locked, boolean hostAway,
                       String leaderboard, String stageName, int questions, RoundView round, TimerView timer,
                       DisplayView display, List<Standings.Row> standings, long createdAt, Long startedAt, Long finishedAt) {
    }

    public record Me(UUID id, String name, String status, boolean ready) {
    }

    public record Person(UUID id, String name, boolean connected) {
    }

    public record HostPerson(UUID id, String name, String status, boolean ready, boolean connected, long joinedAt) {
    }

    public record Scoring(int correct, int incorrect, int partial) {
    }

    public record HostSettings(int capacity, boolean lateJoin, boolean requireApproval, boolean hasPasscode,
                               boolean spectators, int questionSeconds, int answerSeconds, Scoring scoring) {
    }

    public record Score(UUID id, long seq, UUID participantId, int question, int delta, String action, String note, long at, UUID reverses) {
    }

    public record LogLine(long seq, long at, String kind, RoomEvents.Data data) {
    }

    /** For players. `buzzes` counts their own accepted presses. */
    public record ParticipantView(Game game, Me me, long buzzes) {
    }

    /** For the big screen and spectators. */
    public record PublicView(Game game, List<Person> people) {
    }

    public record HostView(Game game, HostSettings settings, List<HostPerson> people, List<Score> scores, List<LogLine> log) {
    }

    private Views() {
    }

    static HostView host(Snapshot s, Presence presence) {
        Room r = s.room();
        Stage stage = s.stage();
        return new HostView(game(s, presence, true, true),
                new HostSettings(r.capacity(), r.lateJoin(), r.requireApproval(), r.passcodeHash() != null, r.spectators(),
                        r.questionSeconds(), r.answerSeconds(),
                        new Scoring(stage.pointsCorrect(), stage.pointsIncorrect(), stage.pointsPartial())),
                s.participants().stream().map(p -> new HostPerson(p.id(), p.name(), lower(p.status()), p.ready(),
                        presence.players().contains(p.id()), p.joinedAt())).toList(),
                s.scores().stream().map(e -> new Score(e.id(), e.seq(), e.participantId(), e.question(), e.delta(), e.action(),
                        e.note(), e.at().toEpochMilli(), e.reversesId())).toList(),
                s.events().stream().filter(e -> e.kind() != RoomEvents.Kind.QUIET)
                        .map(e -> new LogLine(e.seq(), e.at().toEpochMilli(), lower(e.kind()), e.data())).toList());
    }

    static PublicView forPublic(Snapshot s, Presence presence) {
        return new PublicView(game(s, presence, scoresVisible(s), true),
                s.participants().stream().filter(Participant::active)
                        .map(p -> new Person(p.id(), p.name(), presence.players().contains(p.id()))).toList());
    }

    static ParticipantView participant(Snapshot s, Presence presence, UUID id) {
        Participant me = s.participants().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
        Predicate<RoomEvents.Event> mine = e -> e.kind() == RoomEvents.Kind.BUZZ && !e.data().practice()
                && id.equals(e.data().participantId());
        // Until approved, and after removal, a player learns nothing about the game.
        boolean inGame = me.competing();
        return new ParticipantView(game(s, presence, inGame && scoresVisible(s), inGame),
                new Me(me.id(), me.name(), lower(me.status()), me.ready()), s.events().stream().filter(mine).count());
    }

    static boolean scoresVisible(Snapshot s) {
        Room r = s.room();
        if (r.finished()) return true;
        boolean playing = s.attempt() != null && s.attempt().status() != Attempt.Status.RESOLVED;
        return !r.hideScores() && !r.leaderboard().equals("hidden") && !(r.leaderboard().equals("between-rounds") && playing);
    }

    private static Game game(Snapshot s, Presence presence, boolean withScores, boolean withRound) {
        Room r = s.room();
        Attempt a = s.attempt();
        String phase = RoomEvents.phase(r.status(), a == null ? null : a.status().name());
        Timer t = r.timer();
        return new Game(r.code(), r.name(), r.suspended() ? "suspended" : r.finished() ? "finished" : "open", phase,
                r.paused(), r.locked(), r.status() == Room.Status.LIVE && !presence.hostHere(), r.leaderboard(),
                s.stage().name(), s.stage().questions(), withRound ? round(s, withScores) : new RoundView(null, 1, 1, false, null, null, List.of(), null),
                t == null ? null : new TimerView(t.kind(), t.totalMs(), t.remainingMs(), millis(t.endsAt())),
                new DisplayView(r.scene(), withRound ? r.announcement() : "", r.hideScores()),
                withScores ? Standings.of(s.participants(), s.scores()) : null,
                r.createdAt().toEpochMilli(), millis(r.startedAt()), millis(r.finishedAt()));
    }

    private static RoundView round(Snapshot s, boolean withScores) {
        Attempt a = s.attempt();
        if (a == null) return new RoundView(null, s.room().questionNumber(), 1, false, null, null, List.of(), null);
        BuzzView buzz = null;
        if (a.buzz() != null) {
            Attempt.Buzz b = a.buzz();
            String name = s.participants().stream().filter(p -> p.id().equals(b.participantId())).map(Participant::name).findFirst().orElseThrow();
            buzz = new BuzzView(b.participantId(), name, b.offsetMs(), Objects.requireNonNullElse(b.result(), "ANSWERING").toLowerCase(),
                    withScores ? b.points() : null);
        }
        return new RoundView(a.id(), a.questionNumber(), a.number(), a.practice(), a.outcome() == null ? null : a.outcome().toLowerCase(),
                a.openedAt().toEpochMilli(), List.copyOf(s.excluded()), buzz);
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase();
    }
}
