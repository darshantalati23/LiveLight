package app.livelight.scoring;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.round.Attempt;
import app.livelight.room.Change;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomEvents.Kind;
import app.livelight.room.RoomStore;
import app.livelight.room.Stage;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** Scores are only ever added to. A score is the sum of its entries. Expects the room to be locked. */
@Service
public class ScoreService {

    private final JdbcClient jdbc;
    private final ParticipantService participants;
    private final RoomStore rooms;
    private final RoomEvents events;
    private final TeamService teams;

    ScoreService(JdbcClient jdbc, ParticipantService participants, RoomStore rooms, RoomEvents events, TeamService teams) {
        this.jdbc = jdbc;
        this.participants = participants;
        this.rooms = rooms;
        this.events = events;
        this.teams = teams;
    }

    public List<ScoreEntry> all(UUID roomId) {
        return jdbc.sql("SELECT * FROM score_entries WHERE room_id = ? ORDER BY seq").param(roomId)
                .query((rs, i) -> entry(rs)).list();
    }

    /**
     * Every contestant's total in every stage, added up by PostgreSQL from the append-only
     * ledger. The ledger stays the only record of scores: nothing here is stored, so there is
     * no second copy that could drift. Undo entries are ordinary negative deltas, so reversals
     * and negative scores need no special case. A contestant whose entries cancel out still
     * has a row (total 0), which is how "has scored in this stage" is told apart from "never played".
     *
     * @param upToSeq the newest entry to count, for replaying an earlier moment; Long.MAX_VALUE for now
     * @return stage id → contestant id → total
     */
    public Map<UUID, Map<UUID, Long>> totals(UUID roomId, long upToSeq) {
        Map<UUID, Map<UUID, Long>> totals = new HashMap<>();
        jdbc.sql("SELECT stage_id, contestant_id, sum(delta) AS total FROM score_entries WHERE room_id = ? AND seq <= ? GROUP BY stage_id, contestant_id")
                .param(roomId).param(upToSeq)
                .query((rs, i) -> totals.computeIfAbsent(rs.getObject("stage_id", UUID.class), s -> new HashMap<>())
                        .put(rs.getObject("contestant_id", UUID.class), rs.getLong("total"))).list();
        return totals;
    }

    /**
     * One entry of the ledger as an organiser sees it.
     *
     * @param by       who made it, as the history recorded at the time
     * @param reversed whether a later undo has taken it back
     */
    public record Line(ScoreEntry entry, String by, boolean reversed) {
    }

    /**
     * Newest first, `limit` entries older than `beforeSeq`. A cursor on `seq` (not an offset)
     * keeps pages stable while new entries are added: they always have higher numbers.
     * Two entries never share a seq in practice (one change, one event, one entry), and `id`
     * breaks any tie so the order is total.
     */
    public List<Line> page(UUID roomId, long beforeSeq, int limit) {
        return jdbc.sql("""
                SELECT e.*, COALESCE(v.data->>'by', 'Host') AS by,
                       EXISTS (SELECT 1 FROM score_entries u WHERE u.reverses_id = e.id) AS reversed
                FROM score_entries e LEFT JOIN room_events v ON v.room_id = e.room_id AND v.seq = e.seq
                WHERE e.room_id = ? AND e.seq < ? ORDER BY e.seq DESC, e.id DESC LIMIT ?""")
                .param(roomId).param(beforeSeq).param(limit)
                .query((rs, i) -> new Line(entry(rs), rs.getString("by"), rs.getBoolean("reversed"))).list();
    }

    public long count(UUID roomId) {
        return jdbc.sql("SELECT count(*) FROM score_entries WHERE room_id = ?").param(roomId).query(Long.class).single();
    }

    /** The newest entry an "Undo last" would take back, however far back it is. Null if none. */
    public Line undoable(UUID roomId) {
        return jdbc.sql("""
                SELECT e.*, COALESCE(v.data->>'by', 'Host') AS by, false AS reversed
                FROM score_entries e LEFT JOIN room_events v ON v.room_id = e.room_id AND v.seq = e.seq
                WHERE e.room_id = ? AND e.action <> 'undo' AND NOT EXISTS (SELECT 1 FROM score_entries u WHERE u.reverses_id = e.id)
                ORDER BY e.seq DESC, e.id DESC LIMIT 1""")
                .param(roomId).query((rs, i) -> new Line(entry(rs), rs.getString("by"), false)).optional().orElse(null);
    }

    private static ScoreEntry entry(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ScoreEntry(rs.getObject("id", UUID.class), rs.getLong("seq"),
                rs.getObject("participant_id", UUID.class), rs.getInt("question_number"), rs.getString("action"),
                rs.getInt("delta"), rs.getString("note"), rs.getObject("reverses_id", UUID.class),
                instant(rs, "created_at"), rs.getObject("contestant_id", UUID.class), rs.getObject("stage_id", UUID.class),
                rs.getObject("round_id", UUID.class), rs.getObject("buzz_id", UUID.class), rs.getObject("recorded_by", UUID.class));
    }

    /** Points for a judged answer. The unique `buzz_id` refuses a second entry for the same answer. */
    public void recordAnswer(Change change, long seq, Attempt attempt, String action, int points) {
        Attempt.Buzz buzz = attempt.buzz();
        insert(change, seq, buzz.contestantId(), buzz.participantId(), attempt.stageId(), attempt.roundId(),
                attempt.questionNumber(), buzz.id(), null, action, points, "");
    }

    public void adjust(Change change, UUID contestantId, UUID stageId, int delta, String action, String note) {
        boolean matches = switch (action) {
            case "bonus" -> delta > 0;
            case "penalty" -> delta < 0;
            case "correction" -> delta != 0;
            default -> false;
        };
        if (!matches) throw new Rejection(RejectionCode.INVALID, "The points don’t match the kind of change");
        UUID roomId = change.room().id();
        Stage current = rooms.stage(roomId);
        if (jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM attempts a JOIN rounds r ON r.id = a.round_id
                               WHERE a.id = ? AND r.practice)
                """).param(change.room().currentAttemptId()).query(Boolean.class).single())
            throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Clear the practice round before adjusting scores");
        if (stageId != null && !current.id().equals(stageId))
            throw new Rejection(RejectionCode.STALE_ROUND, "The active stage changed");
        if (current.ordinal() > 1 && stageId == null)
            throw new Rejection(RejectionCode.STALE_ROUND, "Name the stage for this adjustment");
        if (current.ordinal() > 1 && !jdbc.sql("SELECT EXISTS (SELECT 1 FROM stage_eligibility WHERE stage_id = ? AND contestant_id = ?)")
                .param(current.id()).param(contestantId).query(Boolean.class).single())
            throw new Rejection(RejectionCode.NOT_ELIGIBLE, "That contestant did not qualify for this stage");
        String name;
        UUID contribution = null;
        if (change.room().teamPlay()) {
            name = TeamService.require(teams.all(roomId), contestantId).name();
        } else {
            Participant p = participants.require(roomId, contestantId);
            if (!p.competing()) throw new Rejection(RejectionCode.NOT_FOUND, "That player is not competing");
            name = p.name();
            contribution = p.id();
        }
        long seq = events.append(change, Kind.SCORE, name + " " + signed(delta) + " (" + action + ")", contribution, null);
        insert(change, seq, contestantId, contribution, current.id(), null, change.room().questionNumber(), null, null, action, delta, note);
    }

    /** Names the entry, so two quick presses cannot undo two different scores. */
    public void undo(Change change, UUID entryId) {
        UUID roomId = change.room().id();
        // Two indexed lookups instead of reading the room's whole ledger. The room lock makes
        // the check and the insert below atomic; UNIQUE (reverses_id) would refuse a second undo anyway.
        ScoreEntry entry = jdbc.sql("SELECT * FROM score_entries WHERE id = ? AND room_id = ?").param(entryId).param(roomId)
                .query((rs, i) -> entry(rs)).optional()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "That score entry is not in this room"));
        if (entry.reversesId() != null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "An undo can’t be undone");
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM score_entries WHERE reverses_id = ?)").param(entryId).query(Boolean.class).single())
            throw new Rejection(RejectionCode.ALREADY_DONE);
        String name = change.room().teamPlay() ? TeamService.require(teams.all(roomId), entry.contestantId()).name()
                : participants.require(roomId, entry.contestantId()).name();
        long seq = events.append(change, Kind.SCORE, "Undid " + signed(entry.delta()) + " for " + name, entry.participantId(), null);
        insert(change, seq, entry.contestantId(), entry.participantId(), entry.stageId(), entry.roundId(), entry.question(), null, entryId, "undo", -entry.delta(),
                "Reverses " + entry.action() + " on question " + entry.question());
    }

    private void insert(Change change, long seq, UUID contestant, UUID participant, UUID stage, UUID round, int question,
                        UUID buzzId, UUID reversesId, String action, int delta, String note) {
        jdbc.sql("""
                INSERT INTO score_entries (id, room_id, seq, participant_id, contestant_id, stage_id, round_id, question_number,
                                           buzz_id, reverses_id, action, delta, note, created_at, recorded_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(UUID.randomUUID()).param(change.room().id()).param(seq).param(participant).param(contestant).param(stage)
                .param(round).param(question).param(buzzId).param(reversesId).param(action).param(delta).param(note)
                .param(time(change.now())).param(change.hostAuditId()).update();
    }

    public static String signed(int n) {
        return n > 0 ? "+" + n : "−" + Math.abs(n);
    }
}
