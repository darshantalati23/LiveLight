package app.livelight.live;

import java.util.List;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.crew.Organisers;
import app.livelight.room.Room;
import app.livelight.room.RoomStore;
import app.livelight.scoring.ScoreService;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The older part of the score ledger, which the live desk no longer carries (SnapshotLoader).
 * Lets an organiser look through, and undo, any entry however far back, a page at a time.
 */
@RestController
class HistoryController {

    private static final int MAX_PAGE = 100;

    /**
     * Newest first.
     *
     * @param next pass as `before` for the following page; null when there is none
     */
    record ScorePage(List<Views.Score> scores, Long next, long total) {
    }

    private final RoomStore rooms;
    private final Organisers organisers;
    private final ScoreService scores;
    private final AttemptLimiter limiter;

    HistoryController(RoomStore rooms, Organisers organisers, ScoreService scores, AttemptLimiter limiter) {
        this.rooms = rooms;
        this.organisers = organisers;
        this.scores = scores;
        this.limiter = limiter;
    }

    /** Whoever sees scores on the desk (Views.cohost) may read them here: the host, the owner, or such a co-host. */
    @GetMapping("/api/v1/rooms/{code}/scores")
    @Transactional(readOnly = true)
    ScorePage scores(@PathVariable String code, @RequestParam(required = false) Long before,
                     @RequestParam(defaultValue = "50") int limit, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        UUID who = organisers.requireAny(request, room, Permission.SEES_SCORES);
        limiter.begin("score history", who.toString(), 120);
        int size = Math.clamp(limit, 1, MAX_PAGE);
        // One more than asked, to know whether another page follows.
        List<ScoreService.Line> lines = scores.page(room.id(), before == null ? Long.MAX_VALUE : before, size + 1);
        List<Views.Score> page = lines.stream().limit(size).map(Views.Score::of).toList();
        return new ScorePage(page, lines.size() > size ? page.getLast().seq() : null, scores.count(room.id()));
    }
}
