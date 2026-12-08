package app.livelight.room;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.round.Attempt;
import app.livelight.round.RoundStore;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

@Service
public class StageService {
    private final JdbcClient jdbc;
    private final RoomStore rooms;
    private final RoundStore rounds;
    private final ParticipantService participants;
    private final RoomEvents events;

    StageService(JdbcClient jdbc, RoomStore rooms, RoundStore rounds, ParticipantService participants, RoomEvents events) {
        this.jdbc = jdbc;
        this.rooms = rooms;
        this.rounds = rounds;
        this.participants = participants;
        this.events = events;
    }

    public record Rules(String name, String mode, String teamPolicy, int questions, int correct, int incorrect, int partial,
                        int captureMs, int qualifyCount) {
        public Rules {
            if (name.isBlank() || name.codePoints().anyMatch(Character::isISOControl)
                    || !Set.of("classic", "ranked", "rebound").contains(mode)
                    || !Set.of("any", "captain", "selected").contains(teamPolicy))
                throw new Rejection(RejectionCode.INVALID, "Invalid stage name or rules");
        }
    }

    void insert(UUID roomId, int ordinal, Rules rules) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO stages (id, room_id, ordinal, name, questions, points_correct, points_incorrect, points_partial) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .param(id).param(roomId).param(ordinal).param(rules.name()).param(rules.questions())
                .param(rules.correct()).param(rules.incorrect()).param(rules.partial()).update();
        update(id, rules);
    }

    public void save(Change change, UUID id, Rules rules) {
        List<Stage> stages = rooms.stages(change.room().id());
        if (id == null) {
            if (stages.size() >= 20) throw new Rejection(RejectionCode.INVALID, "An event can have up to 20 stages");
            insert(change.room().id(), stages.getLast().ordinal() + 1, rules);
        } else {
            Stage stage = stages.stream().filter(s -> s.id().equals(id)).findFirst()
                    .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "That stage is not in this room"));
            if (stage.status() != Stage.Status.UPCOMING || (stage.ordinal() == 1 && change.room().currentAttemptId() != null))
                throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Only upcoming stages can be edited");
            update(id, rules);
        }
        events.append(change, RoomEvents.Kind.EVENT, "Stage saved: " + rules.name());
    }

    private void update(UUID id, Rules r) {
        jdbc.sql("""
                UPDATE stages SET name = ?, mode = ?, team_policy = ?, questions = ?, points_correct = ?, points_incorrect = ?,
                                  points_partial = ?, capture_ms = ?, qualify_count = ? WHERE id = ?
                """).param(r.name()).param(r.mode()).param(r.teamPolicy()).param(r.questions())
                .param(r.correct()).param(r.incorrect()).param(r.partial()).param(r.captureMs()).param(r.qualifyCount()).param(id).update();
    }

    public void activate(UUID id) {
        jdbc.sql("UPDATE stages SET status = 'ACTIVE' WHERE id = ? AND status = 'UPCOMING'").param(id).update();
    }

    public void markCompleted(UUID id) {
        jdbc.sql("UPDATE stages SET status = 'COMPLETED' WHERE id = ? AND status = 'ACTIVE'").param(id).update();
    }

    public void complete(Change change, UUID id) {
        Stage stage = current(change, id);
        if (stage.status() != Stage.Status.ACTIVE) throw new Rejection(RejectionCode.ALREADY_DONE);
        Attempt attempt = rounds.current(change.room());
        Timer timer = change.room().timer();
        if ((attempt != null && attempt.status() != Attempt.Status.RESOLVED) || (timer != null && timer.remainingMs() > 0))
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Resolve the question and timer before completing this stage");
        markCompleted(id);
        events.append(change, RoomEvents.Kind.EVENT, "Completed " + stage.name());
    }

    public Set<UUID> eligible(Stage stage) {
        if (stage.ordinal() == 1) return Set.of();
        return jdbc.sql("SELECT contestant_id FROM stage_eligibility WHERE stage_id = ?").param(stage.id()).query(UUID.class).set();
    }

    public void advance(Change change, UUID id, UUID nextId, List<UUID> selected) {
        Room room = change.room();
        Stage stage = current(change, id);
        if (stage.status() != Stage.Status.COMPLETED)
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Complete this stage before advancing");
        Stage next = rooms.stages(room.id()).stream()
                .filter(s -> s.status() == Stage.Status.UPCOMING).findFirst()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_ALLOWED_NOW, "There is no upcoming stage"));
        if (!next.id().equals(nextId)) throw new Rejection(RejectionCode.NOT_FOUND, "That is not the next stage");
        Set<UUID> qualifiers = new HashSet<>(selected);
        Set<UUID> previous = eligible(stage);
        List<UUID> available = participants.all(room.id()).stream().filter(Participant::competing)
                .map(p -> TeamService.contestant(room, p)).filter(c -> c != null && (stage.ordinal() == 1 || previous.contains(c))).toList();
        if (qualifiers.size() != selected.size() || qualifiers.isEmpty() || !available.containsAll(qualifiers))
            throw new Rejection(RejectionCode.INVALID, "Select distinct contestants from this stage");
        for (UUID contestant : qualifiers)
            jdbc.sql("INSERT INTO stage_eligibility (stage_id, contestant_id, room_id) VALUES (?, ?, ?)")
                    .param(next.id()).param(contestant).param(room.id()).update();
        activate(next.id());
        jdbc.sql("UPDATE rooms SET current_attempt_id = NULL, question_number = 1 WHERE id = ?").param(room.id()).update();
        rooms.saveTimer(room.id(), null);
        events.append(change, RoomEvents.Kind.EVENT, "Started " + next.name());
    }

    private Stage current(Change change, UUID id) {
        Room room = change.room();
        if (room.status() != Room.Status.LIVE || room.paused()) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW);
        Stage current = rooms.stage(room.id());
        if (!current.id().equals(id)) throw new Rejection(RejectionCode.STALE_ROUND, "The active stage changed");
        return current;
    }
}
