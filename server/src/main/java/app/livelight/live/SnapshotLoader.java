package app.livelight.live;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.crew.CohostStore;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomStore;
import app.livelight.room.Stage;
import app.livelight.room.StageService;
import app.livelight.round.Attempt;
import app.livelight.round.RoundStore;
import app.livelight.scoring.ScoreService;

/**
 * Reads what the live screens need, and only that. See docs/performance.md.
 *
 * Until Phase 5 this read the room's whole score ledger and event history on every change,
 * and the host's desk carried both, so its messages grew by about 2 KB per question for
 * the rest of the event. Now the hot state (room, stage, attempt, queue, people, teams) is
 * read as before, scores arrive already added up by PostgreSQL, and history is limited to
 * a fixed number of recent lines. Older history is one request away (DeskController,
 * ReportController); none of it is deleted or summarised away.
 */
@Component
public class SnapshotLoader {

    /** Lines of recent score changes and of the log in a desk. Enough for the screen; older ones are paged. */
    static final int RECENT = 20;

    /**
     * What to read besides the shared state.
     *
     * @param desk    for organisers: recent ledger and log, the undo target, question outcomes
     * @param players for players: each one's count of accepted presses
     */
    public record Needs(boolean desk, boolean players) {
        public static final Needs ALL = new Needs(true, true);
        public static final Needs SHARED = new Needs(false, false);
    }

    private final RoomStore rooms;
    private final RoundStore rounds;
    private final ParticipantService participants;
    private final ScoreService scores;
    private final RoomEvents events;
    private final TeamService teams;
    private final StageService stages;
    private final CohostStore cohosts;

    SnapshotLoader(RoomStore rooms, RoundStore rounds, ParticipantService participants, ScoreService scores, RoomEvents events,
                   TeamService teams, StageService stages, CohostStore cohosts) {
        this.rooms = rooms;
        this.rounds = rounds;
        this.participants = participants;
        this.scores = scores;
        this.events = events;
        this.teams = teams;
        this.stages = stages;
        this.cohosts = cohosts;
    }

    /** Annotated too: calling load(id, needs) on `this` would bypass the proxy and its transaction. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Views.Snapshot load(UUID roomId) {
        return load(roomId, Needs.ALL);
    }

    /**
     * Several queries, one moment in time. REPEATABLE READ makes them all see the
     * same committed state, so a version number always matches the data next to it.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Views.Snapshot load(UUID roomId, Needs needs) {
        Room room = rooms.get(roomId);
        Attempt attempt = rounds.current(room);
        List<Stage> definitions = rooms.stages(roomId);
        Stage current = definitions.stream().filter(s -> s.status() != Stage.Status.UPCOMING).reduce((a, b) -> b).orElse(definitions.getFirst());
        Views.Desk desk = !needs.desk() ? null : new Views.Desk(scores.page(roomId, Long.MAX_VALUE, RECENT).reversed(), scores.count(roomId),
                scores.undoable(roomId), events.recent(roomId, RECENT), rounds.outcomes(current.id()), rounds.judgedQuestions(roomId));
        return new Views.Snapshot(room, current, attempt, attempt == null ? Set.of() : rounds.excluded(attempt.roundId()),
                participants.all(roomId), scores.totals(roomId, Long.MAX_VALUE), teams.all(roomId), definitions,
                definitions.stream().filter(s -> s.ordinal() > 1 && s.status() != Stage.Status.UPCOMING)
                        .collect(Collectors.toMap(Stage::id, stages::eligible)),
                stages.rosters(roomId),
                attempt != null && attempt.ranked() ? rounds.queue(attempt.id()) : List.of(),
                attempt != null && attempt.number() > 1 ? rounds.previous(attempt) : List.of(), cohosts.all(roomId),
                events.last(roomId), desk, needs.players() ? rounds.buzzCounts(roomId) : Map.of());
    }
}
