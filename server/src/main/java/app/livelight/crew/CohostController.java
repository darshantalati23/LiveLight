package app.livelight.crew;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.room.Room;
import app.livelight.room.RoomStore;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Only the host can manage co-hosts. The list itself is part of the host's live view. */
@RestController
@RequestMapping("/api/v1/rooms/{code}")
class CohostController {

    private static final String ROLES = "quizmaster|scorekeeper|assistant|custom";

    record InviteRequest(@NotNull @Size(max = 100) String name, @NotNull @Pattern(regexp = ROLES) String role,
                         @NotNull @Size(max = 9) List<@NotNull String> permissions) {
    }

    record PermissionsRequest(@NotNull @Pattern(regexp = ROLES) String role, @NotNull @Size(max = 9) List<@NotNull String> permissions) {
    }

    record AcceptRequest(@NotNull @Size(max = 100) String token) {
    }

    record Invitation(String token) {
    }

    private final Cohosts cohosts;
    private final RoomStore rooms;
    private final SessionService sessions;
    private final AttemptLimiter limiter;

    CohostController(Cohosts cohosts, RoomStore rooms, SessionService sessions, AttemptLimiter limiter) {
        this.cohosts = cohosts;
        this.rooms = rooms;
        this.sessions = sessions;
        this.limiter = limiter;
    }

    @PostMapping("/cohosts")
    Invitation invite(@PathVariable String code, @Valid @RequestBody InviteRequest body, HttpServletRequest request) {
        return new Invitation(cohosts.invite(host(code, request), body.name(), body.role(), Permission.of(body.permissions())));
    }

    @PostMapping("/cohosts/{id}/invitation")
    Invitation inviteAgain(@PathVariable String code, @PathVariable UUID id, HttpServletRequest request) {
        return new Invitation(cohosts.inviteAgain(host(code, request), id));
    }

    @PutMapping("/cohosts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setPermissions(@PathVariable String code, @PathVariable UUID id, @Valid @RequestBody PermissionsRequest body, HttpServletRequest request) {
        cohosts.setPermissions(host(code, request), id, body.role(), Permission.of(body.permissions()));
    }

    @DeleteMapping("/cohosts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable String code, @PathVariable UUID id, HttpServletRequest request) {
        cohosts.revoke(host(code, request), id);
    }

    /** Exchanges the one-time link for a cookie. */
    @PostMapping("/cohost-sessions")
    ResponseEntity<Void> accept(@PathVariable String code, @Valid @RequestBody AcceptRequest body, HttpServletRequest request) {
        limiter.begin("co-host invitation", limiter.address(request), 30);
        Room room = rooms.requireByCode(code);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cohosts.accept(room, body.token()).toString()).build();
    }

    private Session host(String code, HttpServletRequest request) {
        Session host = sessions.require(request, rooms.requireByCode(code), Role.HOST);
        limiter.begin("co-host changes", host.auditId().toString(), 60);
        return host;
    }
}
