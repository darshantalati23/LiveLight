package app.livelight.report;

import static app.livelight.shared.Sql.instant;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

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
import app.livelight.scoring.ScoreEntry;

/** Counts what is stored. Standings come from the same code as the live screens, so the two cannot disagree. */
@Service
class ReportService {

    private final JdbcClient jdbc;
    private final SnapshotLoader loader;

    ReportService(JdbcClient jdbc, SnapshotLoader loader) {
        this.jdbc = jdbc;
        this.loader = loader;
    }

    /** @param maxLines how much of the ledger and the answers to include. The totals always count `MAX_ROWS` */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    public Report build(UUID roomId, int maxLines) {
        Views.Snapshot s = loader.load(roomId);
        Room room = s.room();
        Map<Long, String> authors = s.events().stream().filter(e -> e.data().by() != null)
                .collect(Collectors.toMap(RoomEvents.Event::seq, e -> e.data().by()));
        Map<UUID, Long> seqs = s.scores().stream().collect(Collectors.toMap(ScoreEntry::id, ScoreEntry::seq));
        Map<UUID, Participant> people = s.participants().stream().collect(Collectors.toMap(Participant::id, Function.identity()));
        Map<UUID, String> contestants = new HashMap<>();
        if (room.teamPlay()) s.teams().forEach(t -> contestants.put(t.id(), t.name()));
        else s.participants().forEach(p -> contestants.put(p.id(), p.name()));

        List<AnswerRow> rows = answers(roomId, contestants, authors(s));
        List<Answer> answers = rows.stream().map(AnswerRow::answer).toList();
        List<Report.LedgerLine> ledger = s.scores().stream().map(e -> new Report.LedgerLine(e.seq(), e.at().toEpochMilli(), e.stageId(), e.question(),
                e.contestantId(), contestants.get(e.contestantId()), e.participantId() == null ? null : people.get(e.participantId()).name(),
                e.action(), e.delta(), e.note(), authors.getOrDefault(e.seq(), "Host"), e.reversesId() == null ? null : seqs.get(e.reversesId()))).toList();

        record Opened(UUID stageId, int count) { }
        Map<UUID, Integer> opened = jdbc.sql("SELECT stage_id, count(*) AS n FROM rounds WHERE room_id = ? AND NOT practice GROUP BY stage_id").param(roomId)
                .query((rs, i) -> new Opened(rs.getObject("stage_id", UUID.class), rs.getInt("n"))).list().stream()
                .collect(Collectors.toMap(Opened::stageId, Opened::count));
        Set<String> answeredQuestions = answers.stream().filter(a -> a.result() != null && !a.result().equals("void"))
                .map(a -> a.stageId() + " " + a.question()).collect(Collectors.toCollection(HashSet::new));
        Counts all = count(answers);

        return new Report(
                new Report.Event(room.code(), room.name(), room.suspended() ? "suspended" : room.status().name().toLowerCase(), room.participation(),
                        room.createdAt().toEpochMilli(), room.startedAt() == null ? null : room.startedAt().toEpochMilli(),
                        room.finishedAt() == null ? null : room.finishedAt().toEpochMilli(), people.size(),
                        (int) people.values().stream().filter(Participant::competing).count()),
                new Report.Totals(opened.values().stream().mapToInt(Integer::intValue).sum(), answeredQuestions.size(), all.buzzes(), all.correct(),
                        all.partial(), all.incorrect(), all.passed(), all.voided(),
                        (int) answers.stream().filter(a -> a.result() == null && a.outcome() != null).count(),
                        (int) s.scores().stream().filter(e -> Set.of("bonus", "penalty", "correction").contains(e.action())).count(),
                        (int) s.scores().stream().filter(e -> e.reversesId() != null).count()),
                s.stages().stream().map(t -> new Report.StageResult(t.id(), t.name(), t.mode(), t.status().name().toLowerCase(), t.questions(),
                        opened.getOrDefault(t.id(), 0), t.status() == app.livelight.room.Stage.Status.UPCOMING ? List.of() : Views.standings(s, t))).toList(),
                Views.standings(s, null),
                people(s, rows),
                answers.stream().collect(Collectors.groupingBy(Answer::contestantId)).entrySet().stream()
                        .map(e -> new Report.Tally(e.getKey(), count(e.getValue()), e.getValue().stream().collect(Collectors.groupingBy(Answer::stageId,
                                Collectors.collectingAndThen(Collectors.toList(), ReportService::count))))).toList(),
                first(ledger, maxLines), first(answers, maxLines),
                s.events().stream().allMatch(e -> e.data().action() != null),
                ledger.size() > maxLines || answers.size() > maxLines || answers.size() == MAX_ROWS);
    }

    static final int MAX_ROWS = 50_000;

    private record AnswerRow(UUID participantId, Answer answer) {
    }

    private List<AnswerRow> answers(UUID roomId, Map<UUID, String> contestants, Map<UUID, String> organisers) {
        return jdbc.sql("""
                SELECT b.*, a.number, a.outcome, d.stage_id, d.question_number, p.name,
                    EXISTS (SELECT 1 FROM score_entries e JOIN score_entries u ON u.reverses_id = e.id WHERE e.buzz_id = b.id) AS undone
                FROM buzzes b JOIN attempts a ON a.id = b.attempt_id JOIN rounds d ON d.id = a.round_id JOIN participants p ON p.id = b.participant_id
                WHERE b.room_id = ? AND NOT d.practice ORDER BY a.opened_at, b.position LIMIT ?""").param(roomId).param(MAX_ROWS)
                .query((rs, i) -> {
                    String result = rs.getString("result"), outcome = rs.getString("outcome");
                    UUID contestant = rs.getObject("contestant_id", UUID.class), judge = rs.getObject("judged_by", UUID.class);
                    return new AnswerRow(rs.getObject("participant_id", UUID.class), new Answer(instant(rs, "accepted_at").toEpochMilli(),
                            rs.getObject("stage_id", UUID.class), rs.getInt("question_number"), rs.getInt("number"), rs.getString("mode"),
                            rs.getInt("position"), rs.getString("name"), contestant, contestants.get(contestant), rs.getLong("offset_ms"),
                            result == null ? null : result.toLowerCase(), rs.getObject("points", Integer.class), rs.getBoolean("undone"),
                            result == null ? null : organisers.getOrDefault(judge, "Host"), outcome == null ? null : outcome.toLowerCase()));
                }).list();
    }

    /** Names by audit id, taken from the history so that revoked co-hosts keep theirs. */
    private static Map<UUID, String> authors(Views.Snapshot s) {
        return s.events().stream().map(RoomEvents.Event::data).filter(d -> d.actorId() != null)
                .collect(Collectors.toMap(RoomEvents.Data::actorId, RoomEvents.Data::by, (a, b) -> a));
    }

    private static List<Report.Person> people(Views.Snapshot s, List<AnswerRow> rows) {
        Map<UUID, List<Answer>> byPerson = rows.stream().collect(Collectors.groupingBy(AnswerRow::participantId,
                Collectors.mapping(AnswerRow::answer, Collectors.toList())));
        // An undo carries the same person as the entry it reverses. A manual bonus to a team has no person.
        Set<UUID> fromAnswers = s.scores().stream().filter(e -> e.buzzId() != null).map(ScoreEntry::id).collect(Collectors.toSet());
        Map<UUID, Long> points = s.scores().stream().filter(e -> e.buzzId() != null || fromAnswers.contains(e.reversesId()))
                .collect(Collectors.groupingBy(ScoreEntry::participantId, Collectors.summingLong(ScoreEntry::delta)));
        return s.participants().stream().map(p -> new Report.Person(p.id(), p.name(), p.status().name().toLowerCase(),
                p.teamId() == null ? null : TeamService.require(s.teams(), p.teamId()).name(),
                count(byPerson.getOrDefault(p.id(), List.of())), points.getOrDefault(p.id(), 0L))).toList();
    }

    private static Counts count(List<Answer> answers) {
        Map<String, Long> results = answers.stream().map(Answer::result).filter(Objects::nonNull)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        int correct = of(results, "correct"), partial = of(results, "partial"), incorrect = of(results, "incorrect");
        return new Counts(answers.size(), correct, partial, incorrect, of(results, "pass"), of(results, "void"), correct + partial + incorrect);
    }

    private static int of(Map<String, Long> results, String key) {
        return results.getOrDefault(key, 0L).intValue();
    }

    private static <T> List<T> first(List<T> list, int max) {
        return list.size() <= max ? list : list.subList(0, max);
    }
}
