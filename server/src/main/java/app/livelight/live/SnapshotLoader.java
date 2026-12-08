package app.livelight.live;

import java.util.Set;
import java.util.List;
import java.util.stream.Collectors;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.crew.CohostStore;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomStore;
import app.livelight.room.StageService;
import app.livelight.room.Stage;
import app.livelight.round.Attempt;
import app.livelight.round.RoundStore;
import app.livelight.scoring.ScoreService;

@Component
public class SnapshotLoader {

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

    /**
     * Several queries, one moment in time. REPEATABLE READ makes them all see the
     * same committed state, so a version number always matches the data next to it.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Views.Snapshot load(UUID roomId) {
        Room room = rooms.get(roomId);
        Attempt attempt = rounds.current(room);
        List<Stage> definitions = rooms.stages(roomId);
        Stage current = definitions.stream().filter(s -> s.status() != Stage.Status.UPCOMING).reduce((a, b) -> b).orElse(definitions.getFirst());
        return new Views.Snapshot(room, current, attempt, attempt == null ? Set.of() : rounds.excluded(attempt.roundId()),
                participants.all(roomId), scores.all(roomId), events.all(roomId), teams.all(roomId), definitions,
                definitions.stream().filter(s -> s.ordinal() > 1 && s.status() != Stage.Status.UPCOMING)
                        .collect(Collectors.toMap(Stage::id, stages::eligible)),
                attempt != null && attempt.ranked() ? rounds.queue(attempt.id()) : List.of(),
                attempt != null && attempt.number() > 1 ? rounds.previous(attempt) : List.of(), cohosts.all(roomId));
    }
}
