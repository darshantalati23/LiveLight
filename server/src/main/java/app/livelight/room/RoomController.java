package app.livelight.room;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.account.AccountService;
import app.livelight.admin.PlatformSettings;
import app.livelight.crew.Organisers;
import app.livelight.participant.Participant;
import app.livelight.participant.ParticipantService;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1")
class RoomController {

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

    record HostedRoom(String code, String name, String status, long createdAt, long players, boolean owned) {
    }

    private final RoomService service;
    private final RoomStore rooms;
    private final ParticipantService participants;
    private final SessionService sessions;
    private final AttemptLimiter limiter;
    private final AccountService accounts;
    private final Organisers organisers;
    private final PlatformSettings platform;

    RoomController(RoomService service, RoomStore rooms, ParticipantService participants, SessionService sessions, AttemptLimiter limiter,
                   AccountService accounts, Organisers organisers, PlatformSettings platform) {
        this.service = service;
        this.rooms = rooms;
        this.participants = participants;
        this.sessions = sessions;
        this.limiter = limiter;
        this.accounts = accounts;
        this.organisers = organisers;
        this.platform = platform;
    }

    @PostMapping("/rooms")
    ResponseEntity<CreatedResponse> create(@Valid @RequestBody RoomSetup body, HttpServletRequest request) {
        limiter.begin("create room", limiter.address(request), 30);
        limiter.begin("create room, everyone", "", 300);
        RoomService.Created created = service.create(body, accounts.find(request).orElse(null));
        return ResponseEntity.status(201).header(HttpHeaders.SET_COOKIE, created.cookie().toString())
                .body(new CreatedResponse(created.code(), created.recoveryKey()));
    }

    @GetMapping("/rooms/{code}")
    Preview preview(@PathVariable String code, HttpServletRequest request) {
        Room room = find(code, request);
        if (room.suspended()) throw new Rejection(RejectionCode.SUSPENDED);
        return new Preview(room.code(), room.name(), room.passcodeHash() != null, room.spectators() && platform.get().spectators(), room.entriesOpen(),
                room.finished(), existingPlayer(request, room).isPresent(), room.participation(), room.selfSelectTeams());
    }

    @PostMapping("/rooms/{code}/participants")
    ResponseEntity<Void> join(@PathVariable String code, @Valid @RequestBody JoinRequest body, HttpServletRequest request) {
        Room room = find(code, request);
        Optional<Participant> existing = existingPlayer(request, room);
        if (existing.isPresent()) {
            if (existing.get().status() == Participant.Status.REMOVED) throw new Rejection(RejectionCode.REMOVED);
            return ResponseEntity.noContent().build();
        }
        if (room.passcodeHash() != null) {
            // Allows for a hall on one address making honest typing mistakes: only wrong ones count,
            // so a hall typing the right one at the same moment never refuses itself.
            AttemptLimiter.Mistakes mine = limiter.mistakes("passcode", limiter.address(request) + " " + room.code(), 100);
            // Every try costs a bcrypt comparison, so all of them count here, first; right ones are refunded.
            AttemptLimiter.Try anyone = limiter.begin("passcode, one room", room.code(), 300);
            if (!service.passcodeMatches(room, body.passcode())) {
                mine.wrong();
                throw new Rejection(RejectionCode.BAD_PASSCODE);
            }
            anyone.succeeded();
        }
        // A full room of 500 can join within a minute. A script filling the room is slowed down.
        // Counted after the passcode, so wrong guesses cannot keep the real players out.
        limiter.begin("join", room.code(), 600);
        return withCookie(service.join(room, body.name()));
    }

    @PostMapping("/rooms/{code}/host-sessions")
    ResponseEntity<Void> recover(@PathVariable String code, @Valid @RequestBody RecoverRequest body, HttpServletRequest request) {
        Room room = find(code, request);
        AttemptLimiter.Try attempt = limiter.begin("recovery key", limiter.address(request) + " " + room.code(), 10);
        // Each try costs a bcrypt comparison, so strangers together get a limit too. The right key is refunded below.
        AttemptLimiter.Try anyone = limiter.begin("recovery key, one room", room.code(), 60);
        ResponseCookie cookie = service.recover(room, body.recoveryKey());
        attempt.succeeded();
        anyone.succeeded();
        return withCookie(cookie);
    }

    @PostMapping("/rooms/{code}/recovery-key")
    RecoveryKeyResponse replaceRecoveryKey(@PathVariable String code, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        return new RecoveryKeyResponse(service.replaceRecoveryKey(sessions.require(request, room, Role.HOST)));
    }

    /** Puts a guest room into the signed-in account. Needs the host's session as well: a room code proves nothing. */
    @PostMapping("/rooms/{code}/owner")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void claim(@PathVariable String code, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        service.claim(sessions.require(request, room, Role.HOST), accounts.require(request));
    }

    /** What to fill in to create the same event again. Contains no people, scores or passcode. */
    @GetMapping("/rooms/{code}/setup")
    RoomSetup setup(@PathVariable String code, HttpServletRequest request) {
        Room room = rooms.requireByCode(code);
        organisers.require(request, room, Permission.SETTINGS);
        return service.setup(room);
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
                    room.get().createdAt().toEpochMilli(), players, room.get().ownerId() != null));
        }
        return list;
    }

    /** Looks a room up for a stranger. Only unknown codes count, so trying codes at random is slow. */
    private Room find(String code, HttpServletRequest request) {
        String address = limiter.address(request);
        AttemptLimiter.Try miss = limiter.begin("unknown room code", address, 300);
        Room room = rooms.requireByCode(code);
        miss.succeeded();
        return room;
    }

    private Optional<Participant> existingPlayer(HttpServletRequest request, Room room) {
        Optional<Session> session = sessions.find(request, room, Role.PARTICIPANT);
        return session.map(s -> participants.require(room.id(), s.participantId()));
    }

    private static ResponseEntity<Void> withCookie(ResponseCookie cookie) {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build();
    }
}
