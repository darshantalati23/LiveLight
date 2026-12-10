package app.livelight.report;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.crew.Organisers;
import app.livelight.room.Room;
import app.livelight.room.RoomStore;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Reports, replay and downloads, for the room's organisers only. */
@RestController
@RequestMapping("/api/v1/rooms/{code}")
class ReportController {

    /** Enough for any ordinary event on screen. Downloads contain everything. */
    private static final int LINES_ON_SCREEN = 5_000;

    private final ReportService reports;
    private final ReplayService replay;
    private final RoomStore rooms;
    private final Organisers organisers;
    private final AttemptLimiter limiter;
    /** Reports read a lot. At most three at once, so they can never take the connections a live event needs. */
    private final Semaphore slots = new Semaphore(3);

    ReportController(ReportService reports, ReplayService replay, RoomStore rooms, Organisers organisers, AttemptLimiter limiter) {
        this.reports = reports;
        this.replay = replay;
        this.rooms = rooms;
        this.organisers = organisers;
        this.limiter = limiter;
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

    /**
     * Every line, however large the event (LL-005): written straight to the response while it is
     * read, never held whole in memory. Who may download, and whether the file exists, is decided
     * before the first byte, so refusals still get their proper status.
     */
    @GetMapping("/export/{file}")
    void export(@PathVariable String code, @PathVariable String file, HttpServletRequest request, HttpServletResponse response) throws IOException {
        Room room = room(code, request, "export", 30);
        if (!ReportService.FILES.contains(file)) throw new Rejection(RejectionCode.NOT_FOUND);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"livelight-" + room.code() + "-" + file + "\"");
        response.setContentType(file.endsWith(".csv") ? "text/csv; charset=utf-8" : "application/json");
        Writer out = new BufferedWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8), 64 * 1024);
        withSlot(() -> {
            try {
                reports.export(room.id(), file, out);
            } catch (RuntimeException e) {
                // Nothing sent yet: the error replaces the download, file name included. Once bytes
                // have gone, the error cuts the transfer, so the browser reports a failed download
                // instead of saving a short file. Unflushed output is simply dropped.
                if (!response.isCommitted()) response.reset();
                throw e;
            }
            return null;
        });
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
