package app.livelight.room;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1")
class RoomController {

    /** A control character in a name would be a mistake at best, and PostgreSQL rejects NUL outright. */
    private static final String PLAIN_TEXT = "\\P{Cntrl}*";

    record ScoringRequest(@Min(0) @Max(10_000) int correct, @Min(-10_000) @Max(0) int incorrect, @Min(0) @Max(10_000) int partial) {
    }

    /** A passcode of at most 24 characters always fits bcrypt's 72 bytes. */
    record CreateRequest(
            @NotBlank @Size(max = 60) @Pattern(regexp = PLAIN_TEXT) String name,
            @Min(2) @Max(500) int capacity, boolean lateJoin, boolean requireApproval,
            @NotNull @Size(max = 24) @Pattern(regexp = PLAIN_TEXT) String passcode,
            @NotNull @Pattern(regexp = "live|between-rounds|hidden") String leaderboard, boolean spectators,
            @Min(0) @Max(600) int questionSeconds, @Min(0) @Max(600) int answerSeconds,
            @Min(1) @Max(100) int questions, @NotNull @Valid ScoringRequest scoring,
            @Pattern(regexp = "individual|team") String participation, Boolean selfSelectTeams,
            @Size(max = 20) List<@NotNull @Valid StageRequest> stages,
            @Size(max = 500) List<@NotBlank @Size(max = 24) @Pattern(regexp = PLAIN_TEXT) String> teamNames) {
    }

    record StageRequest(
            @NotBlank @Size(max = 60) @Pattern(regexp = PLAIN_TEXT) String name,
            @NotNull @Pattern(regexp = "classic|ranked|rebound") String mode,
            @NotNull @Pattern(regexp = "any|captain|selected") String teamPolicy,
            @Min(1) @Max(100) int questions, @NotNull @Valid ScoringRequest scoring,
            @Min(100) @Max(5000) int captureMs, @Min(0) @Max(500) int qualifyCount) {
    }

    record JoinRequest(@NotNull @Size(max = 100) String name, @Size(max = 24) String passcode) {
    }

    record RecoverRequest(@NotNull @Size(max = 60) String recoveryKey) {
    }

    record CreatedResponse(String code, String recoveryKey) {
    }

    record RecoveryKeyResponse(String recoveryKey) {
    }

    record Preview(String code, String name, boolean needsPasscode, boolean spectators, boolean entriesOpen, boolean finished, boolean joined,
                   String participation, boolean selfSelectTeams) {
    }

    record HostedRoom(String code, String name, String status, long createdAt, long players) {
    }

    private final RoomService service;
    private final RoomStore rooms;
    private final ParticipantService participants;
    private final SessionService sessions;
    private final AttemptLimiter limiter;

    RoomController(RoomService service, RoomStore rooms, ParticipantService participants, SessionService sessions, AttemptLimiter limiter) {
        this.service = service;
        this.rooms = rooms;
        this.participants = participants;
        this.sessions = sessions;
        this.limiter = limiter;
    }

    @PostMapping("/rooms")
    ResponseEntity<CreatedResponse> create(@Valid @RequestBody CreateRequest body, HttpServletRequest request) {
        limiter.begin(request, "create", 30);
        RoomService.Created created = service.create(body);
        return ResponseEntity.status(201).header(HttpHeaders.SET_COOKIE, created.cookie().toString())
                .body(new CreatedResponse(created.code(), created.recoveryKey()));
    }

    @GetMapping("/rooms/{code}")
    Preview preview(@PathVariable String code, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        if (room.suspended()) throw new Rejection(RejectionCode.SUSPENDED);
        return new Preview(room.code(), room.name(), room.passcodeHash() != null, room.spectators(), room.entriesOpen(),
                room.finished(), existingPlayer(request, room).isPresent(), room.participation(), room.selfSelectTeams());
    }

    @PostMapping("/rooms/{code}/participants")
    ResponseEntity<Void> join(@PathVariable String code, @Valid @RequestBody JoinRequest body, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        Optional<Participant> existing = existingPlayer(request, room);
        if (existing.isPresent()) {
            if (existing.get().status() == Participant.Status.REMOVED) throw new Rejection(RejectionCode.REMOVED);
            return ResponseEntity.noContent().build();
        }
        if (room.passcodeHash() != null) {
            AttemptLimiter.Try attempt = limiter.begin(request, "passcode " + room.code(), 30);
            if (!service.passcodeMatches(room, body.passcode())) throw new Rejection(RejectionCode.BAD_PASSCODE);
            attempt.succeeded();
        }
        return withCookie(service.join(room, body.name()));
    }

    @PostMapping("/rooms/{code}/host-sessions")
    ResponseEntity<Void> recover(@PathVariable String code, @Valid @RequestBody RecoverRequest body, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        AttemptLimiter.Try attempt = limiter.begin(request, "recover " + room.code(), 10);
        ResponseCookie cookie = service.recover(room, body.recoveryKey());
        attempt.succeeded();
        return withCookie(cookie);
    }

    @PostMapping("/rooms/{code}/recovery-key")
    RecoveryKeyResponse replaceRecoveryKey(@PathVariable String code, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        return new RecoveryKeyResponse(service.replaceRecoveryKey(sessions.require(request, room, Role.HOST)));
    }

    /** The rooms whose host cookie this browser holds. */
    @GetMapping("/hosted-rooms")
    List<HostedRoom> hosted(HttpServletRequest request) {
        List<HostedRoom> list = new ArrayList<>();
        if (request.getCookies() == null) return list;
        for (Cookie cookie : request.getCookies()) {
            if (!cookie.getName().startsWith(SessionService.HOST_COOKIE)) continue;
            Optional<Room> room = rooms.findByCode(cookie.getName().substring(SessionService.HOST_COOKIE.length()));
            if (room.isEmpty() || sessions.find(request, room.get(), Role.HOST).isEmpty()) continue;
            long players = participants.all(room.get().id()).stream().filter(Participant::competing).count();
            list.add(new HostedRoom(room.get().code(), room.get().name(), room.get().status().name().toLowerCase(),
                    room.get().createdAt().toEpochMilli(), players));
        }
        return list;
    }

    private Optional<Participant> existingPlayer(HttpServletRequest request, Room room) {
        Optional<Session> session = sessions.find(request, room, Role.PARTICIPANT);
        return session.map(s -> participants.require(room.id(), s.participantId()));
    }

    private static ResponseEntity<Void> withCookie(ResponseCookie cookie) {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build();
    }
}
