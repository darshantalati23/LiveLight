package app.livelight.live;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonInclude;

import app.livelight.crew.CohostStore;
import app.livelight.participant.Participant;
import app.livelight.participant.TeamService;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.Stage;
import app.livelight.room.StageService;
import app.livelight.room.Timer;
import app.livelight.round.Attempt;
import app.livelight.round.RoundStore;
import app.livelight.scoring.ScoreEntry;
import app.livelight.scoring.ScoreService;
import app.livelight.scoring.Standings;
import app.livelight.session.Permission;

/**
 * What each role is sent. Clients only ever receive these records, never database
 * rows, so a new column cannot leak by accident. Hidden scores are left out
 * here rather than hidden on screen.
 */
public final class Views {

    /**
     * One consistent read of everything the views need. Its size depends on the roster and the
     * stages, not on how many questions have been played: see SnapshotLoader.
     *
     * @param totals     stage id → contestant id → points, added up from the whole ledger
     * @param rosters    frozen rosters of completed stages (IND-07)
     * @param cause      the newest event, which produced this version; null for a room with none
     * @param desk       recent history for organisers; null when no organiser is being sent this
     * @param buzzCounts each player's accepted presses; empty when no player is being sent this
     */
    public record Snapshot(Room room, Stage stage, Attempt attempt, Set<UUID> excluded, List<Participant> participants,
                           Map<UUID, Map<UUID, Long>> totals, List<TeamService.Team> teams,
                           List<Stage> stages, Map<UUID, Set<UUID>> qualifiers, Map<UUID, StageService.Roster> rosters,
                           List<Attempt.Buzz> queue, List<RoundStore.Previous> previous, List<CohostStore.Cohost> cohosts,
                           RoomEvents.Event cause, Desk desk, Map<UUID, Long> buzzCounts) {

        /**
         * The same room as it stood after event `seq`, for replay: the people and totals of
         * that moment, and only the rosters frozen by then.
         */
        public Snapshot at(long seq, List<Participant> then, Map<UUID, Map<UUID, Long>> totalsThen) {
            Map<UUID, StageService.Roster> frozen = rosters.entrySet().stream().filter(e -> e.getValue().fromSeq() <= seq)
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            return new Snapshot(room, stage, attempt, excluded, then, totalsThen, teams, stages, qualifiers, frozen, queue, previous,
                    cohosts, cause, null, Map.of());
        }

        /** Points by contestant in one stage, or over the whole event for null. */
        Map<UUID, Long> totalsIn(Stage scope) {
            if (scope != null) return totals.getOrDefault(scope.id(), Map.of());
            Map<UUID, Long> sum = new HashMap<>();
            totals.values().forEach(byContestant -> byContestant.forEach((c, points) -> sum.merge(c, points, Long::sum)));
            return sum;
        }
    }

    /**
     * What an organiser's desk shows of the history: bounded, newest last.
     *
     * @param scores     the newest score changes, at most SnapshotLoader.RECENT
     * @param scoreCount how many there are in all; the rest are paged through DeskController
     * @param undoable   what "Undo last" would take back, however old
     * @param outcomes   question number → "answered" or "missed", for the active stage
     */
    public record Desk(List<ScoreService.Line> scores, long scoreCount, ScoreService.Line undoable, List<RoomEvents.Event> log,
                       Map<Integer, String> outcomes, int judgedQuestions) {
    }

    /** Who is connected right now. Lives in memory, not in the database. */
    public record Presence(boolean hostHere, Set<UUID> players) {
    }

    public record BuzzView(UUID id, UUID participantId, String name, UUID contestantId, String contestantName,
                           long offsetMs, String state, Integer points, int position) {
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
                       DisplayView display, List<Standings.Row> standings, long createdAt, Long startedAt, Long finishedAt,
                       String participation, UUID stageId, String mode, String stageStatus, List<Standings.Row> stageStandings) {
    }

    public record TeamName(UUID id, String name) {}

    public record Me(UUID id, String name, String status, boolean ready, UUID teamId, String teamName,
                     String buzzBlocked, Integer queuePosition, boolean selfSelectTeams) {
    }

    public record Person(UUID id, String name, boolean connected, UUID teamId) {
    }

    public record HostPerson(UUID id, String name, String status, boolean ready, boolean connected, long joinedAt, UUID teamId) {
    }

    public record Scoring(int correct, int incorrect, int partial) {
    }

    public record HostSettings(int capacity, boolean lateJoin, boolean requireApproval, boolean hasPasscode,
                               boolean spectators, int questionSeconds, int answerSeconds, Scoring scoring) {
    }

    /** @param reversed a later undo took this entry back. Empty fields are left out of the message. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Score(UUID id, long seq, UUID participantId, int question, int delta, String action, String note, long at, UUID reverses,
                        UUID contestantId, UUID stageId, UUID roundId, UUID buzzId, UUID recordedBy, String by, boolean reversed) {

        public static Score of(ScoreService.Line line) {
            ScoreEntry e = line.entry();
            return new Score(e.id(), e.seq(), e.participantId(), e.question(), e.delta(), e.action(), e.note(), e.at().toEpochMilli(),
                    e.reversesId(), e.contestantId(), e.stageId(), e.roundId(), e.buzzId(), e.recordedBy(), line.by(), line.reversed());
        }
    }

    /** Who is looking, when it is a co-host. Null for the host. */
    public record You(UUID id, String name, String role, List<String> permissions) {
    }

    public record LogLine(long seq, long at, String kind, LogData data) {
    }

    /**
     * What the desk shows of one line of history: the fields its screens read, without the
     * ones kept for reports and replay (actor, attempt, people, team, action), which the
     * timeline still serves in full. Empty fields are left out of the message.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LogData(String text, String by, int question, int attempt, String phase, boolean practice, UUID participantId,
                          String result, UUID stageId) {

        static LogData of(RoomEvents.Data d) {
            return new LogData(d.text(), d.by(), d.question(), d.attempt(), d.phase(), d.practice(), d.participantId(), d.result(), d.stageId());
        }
    }

    /** For players. `buzzes` counts their own accepted presses. */
    public record ParticipantView(Game game, Me me, long buzzes, List<TeamName> teams) {
    }

    /** For the big screen and spectators. */
    public record PublicView(Game game, List<Person> people, List<TeamName> teams) {
    }

    /**
     * @param scores          the newest score changes only; `scoreCount` says how many exist
     * @param log             the newest lines of the history only; the replay pages hold all of it
     * @param undoable        the entry "Undo last" takes back, or null
     * @param outcomes        "answered" or "missed" by question number, for the active stage
     * @param judgedQuestions questions with at least one judged answer, over the whole event
     */
    public record HostView(Game game, HostSettings settings, List<HostPerson> people, List<Score> scores, List<LogLine> log,
                           List<TeamService.Team> teams, List<Stage> stages, Map<UUID, List<Standings.Row>> stageBoards,
                           List<BuzzView> queue, List<RoundStore.Previous> previous, boolean selfSelectTeams, int eligibleCount,
                           You you, List<CohostStore.Cohost> cohosts, boolean owned, long scoreCount, Score undoable,
                           Map<Integer, String> outcomes, int judgedQuestions) {
    }

    private Views() {
    }

    static HostView host(Snapshot s, Presence presence) {
        return desk(s, presence, true, true, null, s.cohosts());
    }

    /** The host's desk without what this co-host has no use for. */
    static HostView cohost(Snapshot s, Presence presence, CohostStore.Cohost me) {
        boolean scores = Permission.SEES_SCORES.stream().anyMatch(me::may);
        return desk(s, presence, scores, scores || me.may(Permission.ROUNDS), new You(me.id(), me.name(), me.role(), me.permissions()), List.of());
    }

    private static HostView desk(Snapshot s, Presence presence, boolean withScores, boolean withLog, You you, List<CohostStore.Cohost> cohosts) {
        boolean visible = withScores || scoresVisible(s);
        Room r = s.room();
        Stage stage = s.stage();
        Desk d = Objects.requireNonNull(s.desk(), "A desk needs a snapshot loaded with Needs.desk");
        return new HostView(game(s, presence, visible, true),
                new HostSettings(r.capacity(), r.lateJoin(), r.requireApproval(), r.passcodeHash() != null, r.spectators(),
                        r.questionSeconds(), r.answerSeconds(),
                        new Scoring(stage.pointsCorrect(), stage.pointsIncorrect(), stage.pointsPartial())),
                s.participants().stream().map(p -> new HostPerson(p.id(), p.name(), lower(p.status()), p.ready(),
                        presence.players().contains(p.id()), p.joinedAt(), p.teamId())).toList(),
                !withScores ? List.of() : d.scores().stream().map(Score::of).toList(),
                !withLog ? List.of() : d.log().stream()
                        .filter(e -> withScores || e.kind() != RoomEvents.Kind.SCORE && e.kind() != RoomEvents.Kind.JUDGE)
                        .map(e -> new LogLine(e.seq(), e.at().toEpochMilli(), lower(e.kind()), LogData.of(e.data()))).toList(),
                s.teams(), s.stages(), s.stages().stream().filter(t -> visible && t.status() != Stage.Status.UPCOMING)
                        .collect(Collectors.toMap(Stage::id, t -> standings(s, t))),
                s.queue().stream().map(b -> buzz(s, b, visible)).toList(), s.previous(), r.selfSelectTeams(),
                (int) s.participants().stream().filter(p -> blocked(s, p) == null)
                        .map(p -> TeamService.contestant(r, p)).distinct().count(),
                you, cohosts, r.ownerId() != null,
                withScores ? d.scoreCount() : 0, withScores && d.undoable() != null ? Score.of(d.undoable()) : null,
                // Which questions were answered says something about results: only for those who see scores.
                withScores ? d.outcomes() : Map.of(), withScores ? d.judgedQuestions() : 0);
    }

    static PublicView forPublic(Snapshot s, Presence presence) {
        return new PublicView(game(s, presence, scoresVisible(s), true),
                s.participants().stream().filter(Participant::active)
                        .map(p -> new Person(p.id(), p.name(), presence.players().contains(p.id()), p.teamId())).toList(),
                s.teams().stream().map(t -> new TeamName(t.id(), t.name())).toList());
    }

    static ParticipantView participant(Snapshot s, Presence presence, UUID id) {
        Participant me = s.participants().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
        // Until approved, and after removal, a player learns nothing about the game.
        boolean inGame = me.competing();
        UUID contestant = TeamService.contestant(s.room(), me);
        Integer position = !inGame || contestant == null ? null : s.queue().stream().filter(b -> contestant.equals(b.contestantId()))
                .map(Attempt.Buzz::position).findFirst().orElse(null);
        boolean self = s.room().selfSelectTeams() && s.room().status() == Room.Status.LOBBY && s.attempt() == null
                && me.status() != Participant.Status.REMOVED;
        String reason = inGame ? blocked(s, me) : null;
        if (reason == null && position != null) reason = s.room().teamPlay() ? "Your team has already buzzed" : "You have already buzzed";
        return new ParticipantView(game(s, presence, inGame && scoresVisible(s), inGame),
                new Me(me.id(), me.name(), lower(me.status()), me.ready(), me.teamId(), teamName(s, me.teamId()), reason, position, self),
                s.buzzCounts().getOrDefault(me.id(), 0L),
                self ? s.teams().stream().map(t -> new TeamName(t.id(), t.name())).toList() : List.of());
    }

    static boolean scoresVisible(Snapshot s) {
        Room r = s.room();
        if (r.hideScores() || r.scene().equals("hidden")) return false;
        if (r.finished()) return true;
        boolean playing = s.attempt() != null && s.attempt().status() != Attempt.Status.RESOLVED;
        return !r.leaderboard().equals("hidden") && !(r.leaderboard().equals("between-rounds") && playing);
    }

    private static Game game(Snapshot s, Presence presence, boolean withScores, boolean withRound) {
        Room r = s.room();
        Attempt a = s.attempt();
        String phase = RoomEvents.phase(r.status(), a == null ? null : a.status().name());
        Timer t = r.timer();
        if (!withRound) {
            return new Game(r.code(), r.name(), r.suspended() ? "suspended" : "open", "lobby", false, r.locked(),
                    false, r.leaderboard(), "Waiting room", 1, new RoundView(null, 1, 1, false, null, null, List.of(), null),
                    null, new DisplayView("auto", "", true), null, r.createdAt().toEpochMilli(), null, null,
                    r.participation(), null, "classic", "upcoming", null);
        }
        return new Game(r.code(), r.name(), r.suspended() ? "suspended" : r.finished() ? "finished" : "open", phase,
                r.paused(), r.locked(), r.status() == Room.Status.LIVE && !presence.hostHere(), r.leaderboard(),
                s.stage().name(), s.stage().questions(), round(s, withScores),
                t == null ? null : new TimerView(t.kind(), t.totalMs(), t.remainingMs(), millis(t.endsAt())),
                new DisplayView(r.scene(), r.announcement(), r.hideScores()),
                withScores ? standings(s, null) : null,
                r.createdAt().toEpochMilli(), millis(r.startedAt()), millis(r.finishedAt()), r.participation(), s.stage().id(),
                s.stage().mode(), lower(s.stage().status()), withScores ? standings(s, s.stage()) : null);
    }

    private static RoundView round(Snapshot s, boolean withScores) {
        Attempt a = s.attempt();
        if (a == null) return new RoundView(null, s.room().questionNumber(), 1, false, null, null, List.of(), null);
        BuzzView buzz = a.buzz() == null ? null : buzz(s, a.buzz(), withScores);
        return new RoundView(a.id(), a.questionNumber(), a.number(), a.practice(), a.outcome() == null ? null : a.outcome().toLowerCase(),
                a.openedAt().toEpochMilli(), List.copyOf(s.excluded()), buzz);
    }

    private static BuzzView buzz(Snapshot s, Attempt.Buzz b, boolean withScores) {
        String name = s.participants().stream().filter(p -> p.id().equals(b.participantId())).map(Participant::name).findFirst().orElseThrow();
        String contestantName = s.room().teamPlay() ? teamName(s, b.contestantId()) : name;
        Attempt attempt = s.attempt();
        boolean answering = attempt.status() == Attempt.Status.BUZZED && attempt.buzz().id().equals(b.id());
        boolean skipped = attempt.status() == Attempt.Status.RESOLVED ||
                (attempt.buzz() != null && attempt.buzz().position() > b.position());
        String state = Objects.requireNonNullElse(b.result(), answering ? "ANSWERING" : skipped ? "SKIPPED" : "QUEUED").toLowerCase();
        return new BuzzView(b.id(), b.participantId(), name, b.contestantId(), contestantName, b.offsetMs(), state,
                withScores ? b.points() : null, b.position());
    }

    private static String blocked(Snapshot s, Participant p) {
        return TeamService.blocked(s.room(), s.stage(), p, s.teams(), s.qualifiers().getOrDefault(s.stage().id(), Set.of()), s.excluded());
    }

    private static String teamName(Snapshot s, UUID id) {
        return id == null ? null : TeamService.require(s.teams(), id).name();
    }

    /**
     * The same table for live screens, reports, downloads and replay, so they cannot disagree.
     * A completed stage with a frozen roster lists exactly that roster (IND-07); anything else
     * is worked out from the people in the snapshot. Names are always today's: a rename shows
     * everywhere, including in earlier stages and replays, and is documented as such.
     *
     * @param stage null for the whole event
     */
    public static List<Standings.Row> standings(Snapshot s, Stage stage) {
        Map<UUID, Long> totals = s.totalsIn(stage);
        StageService.Roster roster = stage == null ? null : s.rosters().get(stage.id());
        List<Standings.Contestant> contestants;
        if (roster != null) {
            // Anyone with points in the stage is listed too. In practice they are on the roster
            // already: points can only be added to the active stage's contestants.
            Set<UUID> ids = new HashSet<>(roster.contestants());
            ids.addAll(totals.keySet());
            Map<UUID, String> names = new HashMap<>();
            if (s.room().teamPlay()) s.teams().forEach(t -> names.put(t.id(), t.name()));
            else s.participants().forEach(p -> names.put(p.id(), p.name()));
            contestants = ids.stream().filter(names::containsKey).map(id -> new Standings.Contestant(id, names.get(id))).toList();
        } else {
            contestants = Standings.contestants(s.room().teamPlay(), stage, s.participants(), s.teams(), totals.keySet(),
                    stage == null ? Set.of() : s.qualifiers().getOrDefault(stage.id(), Set.of()));
        }
        return Standings.rankTotals(contestants, totals);
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase();
    }
}
