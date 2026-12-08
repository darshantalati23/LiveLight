package app.livelight.live;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

@RestController
class SnapshotController {

    private final LiveAccess access;
    private final RoomPublisher publisher;

    SnapshotController(LiveAccess access, RoomPublisher publisher) {
        this.access = access;
        this.publisher = publisher;
    }

    @GetMapping("/api/v1/rooms/{code}/snapshot")
    Object snapshot(@PathVariable String code, @RequestParam String role, HttpServletRequest request) {
        return publisher.view(access.check(request, code, role));
    }
}
