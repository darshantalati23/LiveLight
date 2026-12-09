package app.livelight.admin;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.zaxxer.hikari.HikariDataSource;

import app.livelight.account.AccountService;
import app.livelight.cluster.Bus;
import app.livelight.account.AccountSession;
import app.livelight.live.RoomPublisher;
import app.livelight.session.AttemptLimiter;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Settings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Running the service, not a competition: there is deliberately no way to judge,
 * score or see a passcode here. Every method starts with `requireAdmin`.
 */
@RestController
@RequestMapping("/api/v1/admin")
class AdminController {

    private static final int PAGE_SIZE = 50;

    record RoomRow(String code, String name, String state, int players, int connected, int capacity, boolean owned, long createdAt, long activeAt) {
    }

    record RoomPage(List<RoomRow> rooms, int total, int pageSize) {
    }

    /** Only numbers this process has measured itself. */
    record Health(String version, long uptimeMs, long databaseMs, int databaseActive, int databaseWaiting, int databaseMax,
                  int openConnections, long memoryUsedMb, long memoryMaxMb, String instance) {
    }

    /**
     * @param replicas   every replica heard from in the last 15 seconds, each with its own count of sockets.
     *                   Their sum is an estimate: each count is up to two seconds old
     * @param redisWorks whether this replica hears Redis. If not, `replicas` lists only itself
     */
    record Overview(Map<String, Integer> rooms, Health health, List<Bus.Peer> replicas, boolean redisWorks) {
    }

    record SuspensionRequest(boolean suspended, @NotBlank @Size(max = 200) String reason) {
    }

    record EmailRequest(@NotNull @Size(max = 254) String email) {
    }

    record AccountStateRequest(@NotNull @Size(max = 254) String email, boolean disabled) {
    }

    record Code(String code) {
    }

    /** A room nobody has touched for a day is called abandoned. `expired` rooms are waiting for the hourly clean-up. */
    private static final String STATE = """
            CASE WHEN expires_at < :now THEN 'expired' WHEN suspended THEN 'suspended' WHEN status = 'FINISHED' THEN 'finished'
                 WHEN active_at < :dayAgo THEN 'abandoned' ELSE lower(status) END""";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final AdminRooms adminRooms;
    private final PlatformSettings platform;
    private final AuditLog audit;
    private final AttemptLimiter limiter;
    private final RoomPublisher publisher;
    private final HikariDataSource pool;
    private final Bus bus;
    private final Settings settings;

    AdminController(JdbcClient jdbc, Clock clock, AccountService accounts, AdminRooms adminRooms, PlatformSettings platform, AuditLog audit,
                    AttemptLimiter limiter, RoomPublisher publisher, HikariDataSource pool, Settings settings, Bus bus) {
        this.bus = bus;
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.adminRooms = adminRooms;
        this.platform = platform;
        this.audit = audit;
        this.limiter = limiter;
        this.publisher = publisher;
        this.pool = pool;
        this.settings = settings;
    }

    @GetMapping("/overview")
    Overview overview(HttpServletRequest request) {
        accounts.requireAdmin(request);
        Map<String, Integer> counts = new TreeMap<>();
        Instant now = clock.instant();
        long before = System.nanoTime();
        jdbc.sql("SELECT " + STATE + " AS state, count(*) AS n FROM rooms GROUP BY 1").param("now", time(now)).param("dayAgo", time(now.minus(Duration.ofDays(1))))
                .query((rs, i) -> counts.put(rs.getString("state"), rs.getInt("n"))).list();
        long databaseMs = (System.nanoTime() - before) / 1_000_000;
        var bean = pool.getHikariPoolMXBean();
        Runtime memory = Runtime.getRuntime();
        return new Overview(counts, new Health(settings.version(), ManagementFactory.getRuntimeMXBean().getUptime(), databaseMs,
                bean.getActiveConnections(), bean.getThreadsAwaitingConnection(), pool.getMaximumPoolSize(), publisher.openConnections(),
                (memory.totalMemory() - memory.freeMemory()) >> 20, memory.maxMemory() >> 20, settings.instance()), bus.replicas(), bus.healthy());
    }

    @GetMapping("/rooms")
    RoomPage rooms(@RequestParam(defaultValue = "") String state, @RequestParam(defaultValue = "") String q,
                   @RequestParam(defaultValue = "0") int page, HttpServletRequest request) {
        accounts.requireAdmin(request);
        Instant now = clock.instant();
        Map<String, Object> params = Map.of("now", time(now), "dayAgo", time(now.minus(Duration.ofDays(1))), "state", state, "q", q,
                "offset", (long) PAGE_SIZE * Math.clamp(page, 0, 100_000));
        String from = " FROM (SELECT *, " + STATE + " AS state FROM rooms) r WHERE (:state = '' OR state = :state)"
                + " AND (strpos(lower(name), lower(:q)) > 0 OR strpos(code, upper(:q)) > 0)";
        int total = jdbc.sql("SELECT count(*)" + from).params(params).query(Integer.class).single();
        List<RoomRow> found = jdbc.sql("SELECT r.*, (SELECT count(*) FROM participants p WHERE p.room_id = r.id AND p.status IN ('ACTIVE', 'SUSPENDED')) AS players"
                        + from + " ORDER BY created_at DESC, id LIMIT " + PAGE_SIZE + " OFFSET :offset").params(params)
                .query((rs, i) -> new RoomRow(rs.getString("code"), rs.getString("name"), rs.getString("state"), rs.getInt("players"),
                        publisher.connectedPlayers(rs.getObject("id", UUID.class)), rs.getInt("capacity"), rs.getObject("owner_id") != null,
                        instant(rs, "created_at").toEpochMilli(), instant(rs, "active_at").toEpochMilli())).list();
        return new RoomPage(found, total, PAGE_SIZE);
    }

    /** Names only, so an administrator can act on a report about one. */
    @GetMapping("/rooms/{code}/names")
    List<String> names(@PathVariable String code, HttpServletRequest request) {
        AccountSession admin = accounts.requireAdmin(request);
        audit.record(admin.accountId(), admin.name(), "room.names_viewed", code, "");
        return jdbc.sql("SELECT p.name FROM participants p JOIN rooms r ON r.id = p.room_id WHERE r.code = ? AND p.status <> 'REMOVED' ORDER BY p.joined_at LIMIT 500")
                .param(code).query(String.class).list();
    }

    @PostMapping("/rooms/{code}/suspension")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void suspend(@PathVariable String code, @Valid @RequestBody SuspensionRequest body, HttpServletRequest request) {
        adminRooms.setSuspended(accounts.requireAdmin(request), code, body.suspended(), body.reason().strip());
    }

    @GetMapping("/settings")
    PlatformSettings.Values settings(HttpServletRequest request) {
        accounts.requireAdmin(request);
        return platform.get();
    }

    @PutMapping("/settings")
    PlatformSettings.Values saveSettings(@Valid @RequestBody PlatformSettings.Values body, HttpServletRequest request) {
        adminRooms.saveSettings(accounts.requireAdmin(request), body);
        return platform.get();
    }

    @GetMapping("/audit")
    List<AuditLog.Entry> audit(@RequestParam(required = false) Long before, HttpServletRequest request) {
        accounts.requireAdmin(request);
        return audit.page(before, PAGE_SIZE);
    }

    @GetMapping("/limits")
    List<AttemptLimiter.Refusals> limits(HttpServletRequest request) {
        accounts.requireAdmin(request);
        return new ArrayList<>(limiter.recentRefusals());
    }

    @PostMapping("/invitations")
    Code invite(HttpServletRequest request) {
        return new Code(accounts.createInvitation(accounts.requireAdmin(request)));
    }

    @PostMapping("/password-resets")
    Code resetPassword(@Valid @RequestBody EmailRequest body, HttpServletRequest request) {
        return new Code(accounts.createPasswordReset(accounts.requireAdmin(request), body.email()));
    }

    @PostMapping("/account-state")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setAccountState(@Valid @RequestBody AccountStateRequest body, HttpServletRequest request) {
        accounts.setDisabled(accounts.requireAdmin(request), body.email(), body.disabled());
    }
}
