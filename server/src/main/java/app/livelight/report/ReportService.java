package app.livelight.report;

import static app.livelight.shared.Sql.instant;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import app.livelight.live.SnapshotLoader;
import app.livelight.live.Views;
import app.livelight.participant.Participant;
import app.livelight.participant.TeamService;
import app.livelight.report.Report.Answer;
import app.livelight.report.Report.Counts;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.Stage;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Counts what is stored. Standings come from the same code as the live screens, so the two cannot disagree.
 *
 * Every number in a report is counted by PostgreSQL over every row (LL-005). Until Phase 5
 * the answers were read into memory with a cap of 50,000, so an event with more had wrong
 * totals, accuracy and tallies, and incomplete downloads. Now only the lists of individual
 * lines are limited, for the screen; downloads stream every line through a database cursor
 * (forEachLedgerLine, forEachAnswer), so they need no cap and little memory.
 */
@Service
class ReportService {

    private final JdbcClient jdbc;
    /** Fetches a thousand rows at a time inside the caller's transaction instead of all of them at once. */
    private final JdbcClient cursor;
    private final SnapshotLoader loader;
    private final RoomEvents events;
    private final JsonMapper json;

    ReportService(JdbcClient jdbc, DataSource dataSource, SnapshotLoader loader, RoomEvents events, JsonMapper json) {
        this.jdbc = jdbc;
        JdbcTemplate streaming = new JdbcTemplate(dataSource);
        streaming.setFetchSize(1_000);
        this.cursor = JdbcClient.create(streaming);
        this.loader = loader;
        this.events = events;
        this.json = json;
    }

    /** Names for the lines of a report, read once. */
    record Names(Map<UUID, String> contestants, Map<UUID, String> people, Map<UUID, String> organisers) {
    }

    /**
     * Everything except the individual lines is complete, whatever the size of the event.
     *
     * @param maxLines how many ledger lines and answers to include; `truncated` says if there were more
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    public Report build(UUID roomId, int maxLines) {
        Views.Snapshot s = loader.load(roomId, SnapshotLoader.Needs.SHARED);
        Room room = s.room();
        Names names = names(s);

        // One grouped row per person, contestant, stage and result: the size of the roster, not of the event.
        Tally overall = new Tally();
        Map<UUID, Tally> byPerson = new HashMap<>();
        Map<UUID, Tally> byContestant = new HashMap<>();
        Map<UUID, Map<UUID, Tally>> byContestantStage = new HashMap<>();
        int[] notReached = {0};
        jdbc.sql("""
                SELECT b.participant_id, b.contestant_id, d.stage_id, b.result, (b.result IS NULL AND a.outcome IS NOT NULL) AS not_reached,
                       count(*) AS n
                FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.room_id = ? AND NOT d.practice
                GROUP BY b.participant_id, b.contestant_id, d.stage_id, b.result, not_reached""").param(roomId)
                .query((rs, i) -> {
                    String result = rs.getString("result");
                    int n = rs.getInt("n");
                    UUID contestant = rs.getObject("contestant_id", UUID.class);
                    overall.add(result, n);
                    byPerson.computeIfAbsent(rs.getObject("participant_id", UUID.class), id -> new Tally()).add(result, n);
                    byContestant.computeIfAbsent(contestant, id -> new Tally()).add(result, n);
                    byContestantStage.computeIfAbsent(contestant, id -> new HashMap<>())
                            .computeIfAbsent(rs.getObject("stage_id", UUID.class), id -> new Tally()).add(result, n);
                    if (rs.getBoolean("not_reached")) notReached[0] += n;
                    return null;
                }).list();

        record Opened(UUID stageId, int count) { }
        Map<UUID, Integer> opened = jdbc.sql("SELECT stage_id, count(*) AS n FROM rounds WHERE room_id = ? AND NOT practice GROUP BY stage_id").param(roomId)
                .query((rs, i) -> new Opened(rs.getObject("stage_id", UUID.class), rs.getInt("n"))).list().stream()
                .collect(Collectors.toMap(Opened::stageId, Opened::count));
        int answeredQuestions = jdbc.sql("""
                SELECT count(DISTINCT (d.stage_id, d.question_number)) FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id
                WHERE d.room_id = ? AND NOT d.practice AND b.result IS NOT NULL AND b.result <> 'VOID'""").param(roomId).query(Integer.class).single();
        record Ledger(int entries, int adjustments, int reversals) { }
        Ledger ledger = jdbc.sql("""
                SELECT count(*) AS entries, count(*) FILTER (WHERE action IN ('bonus', 'penalty', 'correction')) AS adjustments,
                       count(reverses_id) AS reversals FROM score_entries WHERE room_id = ?""").param(roomId)
                .query((rs, i) -> new Ledger(rs.getInt("entries"), rs.getInt("adjustments"), rs.getInt("reversals"))).single();
        // A person's points from their own answers: entries for a judged answer, and undos of those.
        Map<UUID, Long> points = new HashMap<>();
        jdbc.sql("""
                SELECT e.participant_id, sum(e.delta) AS points FROM score_entries e LEFT JOIN score_entries o ON o.id = e.reverses_id
                WHERE e.room_id = ? AND e.participant_id IS NOT NULL AND (e.buzz_id IS NOT NULL OR o.buzz_id IS NOT NULL)
                GROUP BY e.participant_id""").param(roomId)
                .query((rs, i) -> points.put(rs.getObject("participant_id", UUID.class), rs.getLong("points"))).list();

        List<Report.LedgerLine> ledgerLines = new ArrayList<>();
        List<Answer> answers = new ArrayList<>();
        if (maxLines > 0) {
            forEachLedgerLine(roomId, names, maxLines, ledgerLines::add);
            forEachAnswer(roomId, names, maxLines, answers::add);
        }
        Counts all = overall.counts();
        return new Report(
                new Report.Event(room.code(), room.name(), room.suspended() ? "suspended" : room.status().name().toLowerCase(), room.participation(),
                        room.createdAt().toEpochMilli(), room.startedAt() == null ? null : room.startedAt().toEpochMilli(),
                        room.finishedAt() == null ? null : room.finishedAt().toEpochMilli(), s.participants().size(),
                        (int) s.participants().stream().filter(Participant::competing).count()),
                new Report.Totals(opened.values().stream().mapToInt(Integer::intValue).sum(), answeredQuestions, all.buzzes(), all.correct(),
                        all.partial(), all.incorrect(), all.passed(), all.voided(), notReached[0], ledger.adjustments(), ledger.reversals()),
                s.stages().stream().map(t -> new Report.StageResult(t.id(), t.name(), t.mode(), t.status().name().toLowerCase(), t.questions(),
                        opened.getOrDefault(t.id(), 0), t.status() == Stage.Status.UPCOMING ? List.of() : Views.standings(s, t))).toList(),
                Views.standings(s, null),
                s.participants().stream().map(p -> new Report.Person(p.id(), p.name(), p.status().name().toLowerCase(),
                        p.teamId() == null ? null : TeamService.require(s.teams(), p.teamId()).name(),
                        byPerson.getOrDefault(p.id(), new Tally()).counts(), points.getOrDefault(p.id(), 0L))).toList(),
                byContestant.entrySet().stream().map(e -> new Report.Tally(e.getKey(), e.getValue().counts(),
                        byContestantStage.get(e.getKey()).entrySet().stream()
                                .collect(Collectors.toMap(Map.Entry::getKey, x -> x.getValue().counts())))).toList(),
                ledgerLines, answers, events.structured(roomId),
                ledger.entries() > maxLines || all.buzzes() > maxLines);
    }

    /** The names a line needs. Today's names, as everywhere else; organisers by the name the history recorded. */
    Names names(Views.Snapshot s) {
        Map<UUID, String> contestants = new HashMap<>();
        if (s.room().teamPlay()) s.teams().forEach(t -> contestants.put(t.id(), t.name()));
        else s.participants().forEach(p -> contestants.put(p.id(), p.name()));
        Map<UUID, String> organisers = new HashMap<>();
        // Taken from the history, so that revoked co-hosts keep their names. One row per organiser.
        jdbc.sql("""
                SELECT DISTINCT ON (data->>'actorId') (data->>'actorId')::uuid AS actor, data->>'by' AS by
                FROM room_events WHERE room_id = ? AND data->>'actorId' IS NOT NULL ORDER BY data->>'actorId', seq""")
                .param(s.room().id()).query((rs, i) -> organisers.put(rs.getObject("actor", UUID.class), rs.getString("by"))).list();
        return new Names(contestants, s.participants().stream().collect(Collectors.toMap(Participant::id, Participant::name)), organisers);
    }

    static final List<String> FILES = List.of("report.json", "history.json", "standings.csv", "stages.csv", "roster.csv", "answers.csv", "scores.csv");

    /**
     * Writes one download in full, in one consistent read: every ledger line, answer and
     * history line, however many, streamed from a database cursor so memory stays flat.
     * Two minutes is the limit for the whole file, so a stalled client cannot hold a
     * connection for long; ReportController lets three downloads or reports run at once.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 120)
    public void export(UUID roomId, String file, Writer out) {
        Views.Snapshot s = loader.load(roomId, SnapshotLoader.Needs.SHARED);
        Names names = names(s);
        switch (file) {
            case "history.json" -> writeArray(out, each -> cursor.sql("SELECT * FROM room_events WHERE room_id = ? AND kind <> 'QUIET' ORDER BY seq")
                    .param(roomId).query((ResultSet rs) -> {
                        RoomEvents.Event e = events.read(rs);
                        each.accept(new ReplayService.Line(e.seq(), e.at().toEpochMilli(), e.kind().name().toLowerCase(), e.data()));
                    }));
            case "report.json" -> writeReport(out, build(roomId, 0), roomId, names);
            case "answers.csv" -> {
                Map<UUID, String> stages = stageNames(s);
                Csv csv = new Csv(out, "time", "stage", "question", "attempt", "mode", "position", "player", "contestant", "server ms after opening",
                        "result", "points", "undone later", "judged by", "attempt outcome");
                forEachAnswer(roomId, names, 0, a -> csv.row(java.time.Instant.ofEpochMilli(a.at()), stages.get(a.stageId()), a.question(), a.attempt(),
                        a.mode(), a.position(), a.participant(), a.contestant(), a.offsetMs(), a.result(), a.points(), a.undone() ? "yes" : "",
                        a.judgedBy(), a.outcome()));
            }
            case "scores.csv" -> {
                Map<UUID, String> stages = stageNames(s);
                Csv csv = new Csv(out, "entry", "time", "stage", "question", "contestant", "player", "action", "points", "by", "note", "reverses entry");
                forEachLedgerLine(roomId, names, 0, e -> csv.row(e.seq(), java.time.Instant.ofEpochMilli(e.at()), stages.get(e.stageId()), e.question(),
                        e.contestant(), e.participant(), e.action(), e.delta(), e.by(), e.note(), e.reversesSeq()));
            }
            default -> {
                // The tables: as long as the roster, and complete from the summary.
                Report r = build(roomId, 0);
                Csv csv;
                switch (file) {
                    case "standings.csv" -> {
                        csv = new Csv(out, "rank", "name", "score");
                        r.standings().forEach(row -> csv.row(row.rank(), row.name(), row.score()));
                    }
                    case "stages.csv" -> {
                        csv = new Csv(out, "stage", "mode", "rank", "name", "score");
                        r.stages().forEach(t -> t.standings().forEach(row -> csv.row(t.name(), t.mode(), row.rank(), row.name(), row.score())));
                    }
                    case "roster.csv" -> {
                        csv = new Csv(out, "name", "team", "status", "accepted buzzes", "correct", "partial", "incorrect", "passed", "voided", "points from answers");
                        r.people().forEach(p -> csv.row(p.name(), p.team(), p.status(), p.counts().buzzes(), p.counts().correct(), p.counts().partial(),
                                p.counts().incorrect(), p.counts().passed(), p.counts().voided(), p.points()));
                    }
                    default -> throw new IllegalArgumentException(file);
                }
            }
        }
        try {
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<UUID, String> stageNames(Views.Snapshot s) {
        return s.stages().stream().collect(Collectors.toMap(Stage::id, Stage::name));
    }

    /** The whole report as one JSON object, its two long lists written a line at a time. */
    private void writeReport(Writer out, Report summary, UUID roomId, Names names) {
        Report complete = new Report(summary.event(), summary.totals(), summary.stages(), summary.standings(), summary.people(), summary.tallies(),
                List.of(), List.of(), summary.complete(), false);
        JsonGenerator g = generator(json, out);
        g.writeStartObject();
        ((ObjectNode) json.valueToTree(complete)).properties().forEach(p -> {
            if (p.getKey().equals("ledger") || p.getKey().equals("answers")) return;
            g.writeName(p.getKey());
            g.writeTree(p.getValue());
        });
        g.writeName("ledger");
        g.writeStartArray();
        forEachLedgerLine(roomId, names, 0, g::writePOJO);
        g.writeEndArray();
        g.writeName("answers");
        g.writeStartArray();
        forEachAnswer(roomId, names, 0, g::writePOJO);
        g.writeEndArray();
        g.writeEndObject();
        g.flush();
    }

    private void writeArray(Writer out, Consumer<Consumer<Object>> lines) {
        jsonArray(json, out, lines);
    }

    /**
     * A JSON array written line by line. The generator is flushed, never closed: closing would
     * end every open array and object, so a failure halfway (a lost connection, the time limit)
     * would still produce valid JSON that silently lacks the rest. Without it, a failed download
     * stays visibly unfinished. The writer belongs to the caller.
     */
    static void jsonArray(JsonMapper json, Writer out, Consumer<Consumer<Object>> lines) {
        JsonGenerator g = generator(json, out);
        g.writeStartArray();
        lines.accept(g::writePOJO);
        g.writeEndArray();
        g.flush();
    }

    private static JsonGenerator generator(JsonMapper json, Writer out) {
        return json.writerWithDefaultPrettyPrinter().createGenerator(out);
    }

    /**
     * The ledger, oldest first, one line at a time from a database cursor. Call inside a read-only
     * transaction (the cursor needs one); `limit` 0 means every line.
     */
    void forEachLedgerLine(UUID roomId, Names names, int limit, Consumer<Report.LedgerLine> each) {
        cursor.sql("""
                SELECT e.*, COALESCE(v.data->>'by', 'Host') AS by, o.seq AS reverses_seq
                FROM score_entries e LEFT JOIN room_events v ON v.room_id = e.room_id AND v.seq = e.seq
                LEFT JOIN score_entries o ON o.id = e.reverses_id
                WHERE e.room_id = ? ORDER BY e.seq, e.id LIMIT ?""").param(roomId).param(limit == 0 ? Long.MAX_VALUE : limit)
                .query((ResultSet rs) -> {
                    UUID contestant = rs.getObject("contestant_id", UUID.class), participant = rs.getObject("participant_id", UUID.class);
                    each.accept(new Report.LedgerLine(rs.getLong("seq"), instant(rs, "created_at").toEpochMilli(), rs.getObject("stage_id", UUID.class),
                            rs.getInt("question_number"), contestant, names.contestants().get(contestant),
                            participant == null ? null : names.people().get(participant), rs.getString("action"), rs.getInt("delta"),
                            rs.getString("note"), rs.getString("by"), rs.getObject("reverses_seq", Long.class)));
                });
    }

    /** Every accepted press outside practice, in the order they were made; see forEachLedgerLine. */
    void forEachAnswer(UUID roomId, Names names, int limit, Consumer<Answer> each) {
        cursor.sql("""
                SELECT b.*, a.number, a.outcome, a.opened_at, d.stage_id, d.question_number, p.name,
                    EXISTS (SELECT 1 FROM score_entries e JOIN score_entries u ON u.reverses_id = e.id WHERE e.buzz_id = b.id) AS undone
                FROM rounds d JOIN attempts a ON a.round_id = d.id JOIN buzzes b ON b.attempt_id = a.id JOIN participants p ON p.id = b.participant_id
                WHERE d.room_id = ? AND NOT d.practice ORDER BY a.opened_at, b.position, b.id LIMIT ?""")
                .param(roomId).param(limit == 0 ? Long.MAX_VALUE : limit)
                .query((ResultSet rs) -> each.accept(answer(rs, names)));
    }

    private static Answer answer(ResultSet rs, Names names) throws SQLException {
        String result = rs.getString("result"), outcome = rs.getString("outcome");
        UUID contestant = rs.getObject("contestant_id", UUID.class), judge = rs.getObject("judged_by", UUID.class);
        return new Answer(instant(rs, "accepted_at").toEpochMilli(), rs.getObject("stage_id", UUID.class), rs.getInt("question_number"),
                rs.getInt("number"), rs.getString("mode"), rs.getInt("position"), rs.getString("name"), contestant,
                names.contestants().get(contestant), rs.getLong("offset_ms"), result == null ? null : result.toLowerCase(),
                rs.getObject("points", Integer.class), rs.getBoolean("undone"),
                result == null ? null : names.organisers().getOrDefault(judge, "Host"), outcome == null ? null : outcome.toLowerCase());
    }

    /** Adds up answers by result. Mutable, used only while one report is built. */
    private static final class Tally {
        private int buzzes;
        private final Map<String, Integer> results = new HashMap<>();

        void add(String result, int n) {
            buzzes += n;
            if (result != null) results.merge(result.toLowerCase(), n, Integer::sum);
        }

        /** `answered` leaves out voided and passed answers, so it is the fair number to divide `correct` by. */
        Counts counts() {
            int correct = of("correct"), partial = of("partial"), incorrect = of("incorrect");
            return new Counts(buzzes, correct, partial, incorrect, of("pass"), of("void"), correct + partial + incorrect);
        }

        private int of(String key) {
            return results.getOrDefault(key, 0);
        }
    }
}
