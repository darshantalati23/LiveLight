package app.livelight.report;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.crew.Organisers;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomStore;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

/** Reports, replay and downloads, for the room's organisers only. */
@RestController
@RequestMapping("/api/v1/rooms/{code}")
class ReportController {

    /** Enough for any ordinary event on screen. Downloads contain everything. */
    private static final int LINES_ON_SCREEN = 5_000;

    private final ReportService reports;
    private final ReplayService replay;
    private final RoomStore rooms;
    private final RoomEvents events;
    private final Organisers organisers;
    private final AttemptLimiter limiter;
    private final JsonMapper json;
    /** Reports read a lot. At most three at once, so they can never take the connections a live event needs. */
    private final Semaphore slots = new Semaphore(3);

    ReportController(ReportService reports, ReplayService replay, RoomStore rooms, RoomEvents events, Organisers organisers,
                     AttemptLimiter limiter, JsonMapper json) {
        this.reports = reports;
        this.replay = replay;
        this.rooms = rooms;
        this.events = events;
        this.organisers = organisers;
        this.limiter = limiter;
        this.json = json;
    }

    @GetMapping("/report")
    Report report(@PathVariable String code, HttpServletRequest request) {
        Room room = room(code, request, "report", 30);
        return withSlot(() -> reports.build(room.id(), LINES_ON_SCREEN));
    }

    @GetMapping("/timeline")
    ReplayService.Timeline timeline(@PathVariable String code, @RequestParam(defaultValue = "0") int from, HttpServletRequest request) {
        Room room = room(code, request, "replay", 300);
        return withSlot(() -> replay.timeline(room.id(), Math.max(0, from)));
    }

    @GetMapping("/timeline/{seq}")
    ReplayService.Moment moment(@PathVariable String code, @PathVariable long seq, HttpServletRequest request) {
        Room room = room(code, request, "replay", 300);
        return withSlot(() -> replay.moment(room.id(), seq));
    }

    @GetMapping("/export/{file}")
    ResponseEntity<byte[]> export(@PathVariable String code, @PathVariable String file, HttpServletRequest request) {
        Room room = room(code, request, "export", 30);
        String content = withSlot(() -> switch (file) {
            case "history.json" -> json.writerWithDefaultPrettyPrinter().writeValueAsString(events.all(room.id()).stream()
                    .filter(e -> e.kind() != RoomEvents.Kind.QUIET)
                    .map(e -> new ReplayService.Line(e.seq(), e.at().toEpochMilli(), e.kind().name().toLowerCase(), e.data())).toList());
            case "report.json" -> json.writerWithDefaultPrettyPrinter().writeValueAsString(reports.build(room.id(), ReportService.MAX_ROWS));
            case "standings.csv", "stages.csv", "roster.csv", "answers.csv", "scores.csv" -> csv(file, reports.build(room.id(), ReportService.MAX_ROWS));
            default -> throw new Rejection(RejectionCode.NOT_FOUND);
        });
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"livelight-" + room.code() + "-" + file + "\"")
                .header(HttpHeaders.CONTENT_TYPE, file.endsWith(".csv") ? "text/csv; charset=utf-8" : "application/json")
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    private static String csv(String file, Report r) {
        Map<UUID, String> stages = r.stages().stream().collect(Collectors.toMap(Report.StageResult::id, Report.StageResult::name));
        Csv csv;
        switch (file) {
            case "standings.csv" -> {
                csv = new Csv("rank", "name", "score");
                r.standings().forEach(s -> csv.row(s.rank(), s.name(), s.score()));
            }
            case "stages.csv" -> {
                csv = new Csv("stage", "mode", "rank", "name", "score");
                r.stages().forEach(t -> t.standings().forEach(s -> csv.row(t.name(), t.mode(), s.rank(), s.name(), s.score())));
            }
            case "roster.csv" -> {
                csv = new Csv("name", "team", "status", "accepted buzzes", "correct", "partial", "incorrect", "passed", "voided", "points from answers");
                r.people().forEach(p -> csv.row(p.name(), p.team(), p.status(), p.counts().buzzes(), p.counts().correct(), p.counts().partial(),
                        p.counts().incorrect(), p.counts().passed(), p.counts().voided(), p.points()));
            }
            case "answers.csv" -> {
                csv = new Csv("time", "stage", "question", "attempt", "mode", "position", "player", "contestant", "server ms after opening", "result", "points", "undone later", "judged by", "attempt outcome");
                r.answers().forEach(a -> csv.row(Instant.ofEpochMilli(a.at()), stages.get(a.stageId()), a.question(), a.attempt(), a.mode(), a.position(),
                        a.participant(), a.contestant(), a.offsetMs(), a.result(), a.points(), a.undone() ? "yes" : "", a.judgedBy(), a.outcome()));
            }
            default -> {
                csv = new Csv("entry", "time", "stage", "question", "contestant", "player", "action", "points", "by", "note", "reverses entry");
                r.ledger().forEach(e -> csv.row(e.seq(), Instant.ofEpochMilli(e.at()), stages.get(e.stageId()), e.question(), e.contestant(),
                        e.participant(), e.action(), e.delta(), e.by(), e.note(), e.reversesSeq()));
            }
        }
        return csv.toString();
    }

    private Room room(String code, HttpServletRequest request, String action, int perMinute) {
        Room room = rooms.requireByCode(code);
        UUID who = organisers.require(request, room, Permission.HISTORY);
        limiter.begin(action, who.toString(), perMinute);
        return room;
    }

    private <T> T withSlot(Supplier<T> work) {
        // Waiting costs nothing here: no database connection is held yet.
        slots.acquireUninterruptibly();
        try {
            return work.get();
        } finally {
            slots.release();
        }
    }
}
