package app.livelight.room;

import static app.livelight.shared.Sql.instant;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.account.AccountService;
import app.livelight.account.AccountSession;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import jakarta.servlet.http.HttpServletRequest;

/** The signed-in organiser's own events. Every query includes their account id. */
@RestController
@RequestMapping("/api/v1/account/rooms")
class OwnedRoomsController {

    static final int PAGE_SIZE = 20;

    record OwnedRoom(String code, String name, String status, long createdAt, long expiresAt, int players, String participation, int stages, String mode) {
    }

    record Page(List<OwnedRoom> rooms, int total, int pageSize) {
    }

    private final JdbcClient jdbc;
    private final RoomStore rooms;
    private final RoomService service;
    private final AccountService accounts;
    private final SessionService sessions;

    OwnedRoomsController(JdbcClient jdbc, RoomStore rooms, RoomService service, AccountService accounts, SessionService sessions) {
        this.jdbc = jdbc;
        this.rooms = rooms;
        this.service = service;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    /** @param status lobby, live, finished, suspended, or empty for all */
    @GetMapping
    Page list(@RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String q,
              @RequestParam(defaultValue = "0") int page, HttpServletRequest request) {
        // strpos rather than LIKE, so % and _ in a search mean themselves.
        String where = """
                FROM rooms r WHERE r.owner_id = ? AND (? = '' OR ? = CASE WHEN r.suspended THEN 'suspended' ELSE lower(r.status) END)
                AND (strpos(lower(r.name), lower(?)) > 0 OR strpos(r.code, upper(?)) > 0)""";
        List<Object> params = List.of(accounts.require(request).accountId(), status, status, q, q);
        int total = jdbc.sql("SELECT count(*) " + where).params(params).query(Integer.class).single();
        List<OwnedRoom> found = jdbc.sql("""
                SELECT r.*, (SELECT count(*) FROM participants p WHERE p.room_id = r.id AND p.status IN ('ACTIVE', 'SUSPENDED')) AS players,
                       (SELECT count(*) FROM stages s WHERE s.room_id = r.id) AS stages,
                       (SELECT mode FROM stages s WHERE s.room_id = r.id AND s.ordinal = 1) AS mode
                """ + where + " ORDER BY r.created_at DESC, r.id LIMIT " + PAGE_SIZE + " OFFSET ?").params(params).param((long) PAGE_SIZE * Math.clamp(page, 0, 100_000))
                .query((rs, i) -> new OwnedRoom(rs.getString("code"), rs.getString("name"),
                        rs.getBoolean("suspended") ? "suspended" : rs.getString("status").toLowerCase(), instant(rs, "created_at").toEpochMilli(),
                        instant(rs, "expires_at").toEpochMilli(), rs.getInt("players"), rs.getString("participation"), rs.getInt("stages"), rs.getString("mode")))
                .list();
        return new Page(found, total, PAGE_SIZE);
    }

    /** Makes this browser the room's host. */
    @PostMapping("/{code}/host-session")
    ResponseEntity<Void> open(@PathVariable String code, HttpServletRequest request) {
        AccountSession account = accounts.require(request);
        Room room = rooms.requireByCode(code);
        // Already the owner's own host session: a new one would only pile up.
        if (sessions.find(request, room, Role.HOST).map(Session::auditId).filter(account.accountId()::equals).isPresent())
            return ResponseEntity.noContent().build();
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, service.open(room, account).toString()).build();
    }

    @DeleteMapping("/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String code, HttpServletRequest request) {
        AccountSession account = accounts.require(request);
        service.delete(rooms.requireByCode(code), account);
    }
}
