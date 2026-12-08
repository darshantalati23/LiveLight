package app.livelight.live;

import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.participant.ParticipantService;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomStore;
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

    SnapshotLoader(RoomStore rooms, RoundStore rounds, ParticipantService participants, ScoreService scores, RoomEvents events) {
        this.rooms = rooms;
        this.rounds = rounds;
        this.participants = participants;
        this.scores = scores;
        this.events = events;
    }

    /**
     * Several queries, one moment in time. REPEATABLE READ makes them all see the
     * same committed state, so a version number always matches the data next to it.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Views.Snapshot load(UUID roomId) {
        Room room = rooms.get(roomId);
        Attempt attempt = rounds.current(room);
        return new Views.Snapshot(room, rooms.stage(roomId), attempt, attempt == null ? Set.of() : rounds.excluded(attempt.roundId()),
                participants.all(roomId), scores.all(roomId), events.all(roomId));
    }
}
