package app.livelight.live;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.session.AttemptLimiter;
import jakarta.servlet.http.HttpServletRequest;

@RestController
class SnapshotController {

    private final LiveAccess access;
    private final RoomPublisher publisher;
    private final AttemptLimiter limiter;

    SnapshotController(LiveAccess access, RoomPublisher publisher, AttemptLimiter limiter) {
        this.limiter = limiter;
        this.access = access;
        this.publisher = publisher;
    }

    @GetMapping("/api/v1/rooms/{code}/snapshot")
    Object snapshot(@PathVariable String code, @RequestParam String role, HttpServletRequest request) {
        LiveAccess.Grant grant = access.check(request, code, role);
        // Each call reads the whole room, so strangers share one allowance per room and everyone else has their own.
        limiter.begin("snapshot", grant.session() == null ? grant.room().code() : grant.session().tokenHash(), grant.session() == null ? 300 : 60);
        return publisher.view(grant);
    }
}
