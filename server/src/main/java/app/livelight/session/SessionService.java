package app.livelight.session;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import app.livelight.room.Room;
import app.livelight.session.Session.Role;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import app.livelight.shared.Settings;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Sessions are random tokens in cookies. There is one cookie per room and role,
 * so a browser can host one room while playing in another. Only the token's hash is stored.
 */
@Service
public class SessionService {

    public static final String HOST_COOKIE = "ll_host_";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Settings settings;

    SessionService(JdbcClient jdbc, Clock clock, Settings settings) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.settings = settings;
    }

    /** @param accountSessionId the account session this one depends on, or null for a guest host */
    public ResponseCookie issueHost(Room room, UUID accountSessionId) {
        return issue(room, Role.HOST, null, null, accountSessionId, Duration.ofDays(30));
    }

    public ResponseCookie issueCohost(Room room, UUID cohostId) {
        return issue(room, Role.COHOST, null, cohostId, null, Duration.ofDays(30));
    }

    public ResponseCookie issuePlayer(Room room, UUID participantId) {
        return issue(room, Role.PARTICIPANT, participantId, null, null, Duration.ofDays(7));
    }

    private ResponseCookie issue(Room room, Role role, UUID participantId, UUID cohostId, UUID accountSessionId, Duration life) {
        String token = Secrets.token();
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO sessions (token_hash, room_id, role, participant_id, cohost_id, account_session_id, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(Secrets.sha256(token)).param(room.id()).param(role.name()).param(participantId).param(cohostId).param(accountSessionId)
                .param(time(now)).param(time(now.plus(life))).update();
        return cookie(cookieName(role, room.code()), token, life);
    }

    /** Every cookie LiveLight sets goes through here. */
    public ResponseCookie cookie(String name, String value, Duration life) {
        return ResponseCookie.from(name, value).httpOnly(true).secure(settings.secureCookies())
                .sameSite("Strict").path("/api").maxAge(life).build();
    }

    public Optional<Session> find(HttpServletRequest request, Room room, Role role) {
        return cookieValue(request, cookieName(role, room.code())).flatMap(token -> find(Secrets.sha256(token), room.id(), role));
    }

    public static Optional<String> cookieValue(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return Optional.empty();
        for (Cookie cookie : request.getCookies()) if (cookie.getName().equals(name)) return Optional.of(cookie.getValue());
        return Optional.empty();
    }

    public Session require(HttpServletRequest request, Room room, Role role) {
        return find(request, room, role).orElseThrow(() -> new Rejection(RejectionCode.UNAUTHORIZED));
    }

    /**
     * A connection can outlive its session, and a co-host's permissions can change,
     * so this is asked again inside every command's transaction.
     */
    public Optional<Session> refresh(Session session) {
        return find(session.tokenHash(), session.roomId(), session.role());
    }

    public boolean stillValid(Session session) {
        return refresh(session).isPresent();
    }

    /** Which of these sessions in a room the database still accepts. One query for any number of sockets. */
    public Set<String> stillValid(UUID roomId, Collection<String> tokenHashes) {
        Instant now = clock.instant();
        return Set.copyOf(jdbc.sql("""
                SELECT s.token_hash FROM sessions s
                LEFT JOIN cohosts c ON c.id = s.cohost_id
                LEFT JOIN account_sessions x ON x.id = s.account_session_id
                WHERE s.token_hash = ANY(?) AND s.room_id = ? AND s.revoked_at IS NULL AND s.expires_at > ?
                  AND c.revoked_at IS NULL AND (x.id IS NULL OR x.expires_at > ?)""")
                .param(tokenHashes.toArray(String[]::new)).param(roomId).param(time(now)).param(time(now)).query(String.class).list());
    }

    /** Ends every host session, except one if given. */
    public void revokeHosts(UUID roomId, String exceptTokenHash) {
        jdbc.sql("UPDATE sessions SET revoked_at = ? WHERE room_id = ? AND role = 'HOST' AND revoked_at IS NULL AND token_hash IS DISTINCT FROM ?")
                .param(time(clock.instant())).param(roomId).param(exceptTokenHash).update();
    }

    private Optional<Session> find(String tokenHash, UUID roomId, Role role) {
        Instant now = clock.instant();
        return jdbc.sql("""
                SELECT s.participant_id, COALESCE(c.id, x.account_id, s.audit_id) AS audit_id, c.name AS cohost, c.permissions
                FROM sessions s
                LEFT JOIN cohosts c ON c.id = s.cohost_id
                LEFT JOIN account_sessions x ON x.id = s.account_session_id
                WHERE s.token_hash = ? AND s.room_id = ? AND s.role = ? AND s.revoked_at IS NULL AND s.expires_at > ?
                  AND c.revoked_at IS NULL AND (x.id IS NULL OR x.expires_at > ?)""")
                .param(tokenHash).param(roomId).param(role.name()).param(time(now)).param(time(now))
                .query((rs, i) -> {
                    Set<Permission> permissions = role != Role.COHOST ? Set.of()
                            : Permission.of(List.of((String[]) rs.getArray("permissions").getArray()));
                    String name = switch (role) {
                        case HOST -> "Host";
                        case COHOST -> rs.getString("cohost");
                        case PARTICIPANT -> "Participant";
                    };
                    return new Session(tokenHash, roomId, role, rs.getObject("participant_id", UUID.class),
                            rs.getObject("audit_id", UUID.class), name, permissions);
                }).optional();
    }

    private static String cookieName(Role role, String code) {
        return switch (role) {
            case HOST -> HOST_COOKIE;
            case COHOST -> "ll_crew_";
            case PARTICIPANT -> "ll_play_";
        } + code;
    }
}
