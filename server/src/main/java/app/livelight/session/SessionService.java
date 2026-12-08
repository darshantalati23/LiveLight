package app.livelight.session;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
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
    private static final String PLAYER_COOKIE = "ll_play_";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Settings settings;

    SessionService(JdbcClient jdbc, Clock clock, Settings settings) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.settings = settings;
    }

    /** Creates a session and returns the cookie that carries it. */
    public ResponseCookie issue(Room room, Role role, UUID participantId) {
        String token = Secrets.token();
        Duration life = role == Role.HOST ? Duration.ofDays(30) : Duration.ofDays(7);
        Instant now = clock.instant();
        jdbc.sql("INSERT INTO sessions (token_hash, room_id, role, participant_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)")
                .param(Secrets.sha256(token)).param(room.id()).param(role.name()).param(participantId)
                .param(time(now)).param(time(now.plus(life))).update();
        return ResponseCookie.from(cookieName(role, room.code()), token).httpOnly(true).secure(settings.secureCookies())
                .sameSite("Strict").path("/api").maxAge(life).build();
    }

    public Optional<Session> find(HttpServletRequest request, Room room, Role role) {
        if (request.getCookies() == null) return Optional.empty();
        String name = cookieName(role, room.code());
        for (Cookie cookie : request.getCookies())
            if (cookie.getName().equals(name)) return find(Secrets.sha256(cookie.getValue()), room.id(), role);
        return Optional.empty();
    }

    public Session require(HttpServletRequest request, Room room, Role role) {
        return find(request, room, role).orElseThrow(() -> new Rejection(RejectionCode.UNAUTHORIZED));
    }

    /** A connection can outlive its session, so this is asked again for every command. */
    public boolean stillValid(Session session) {
        return find(session.tokenHash(), session.roomId(), session.role()).isPresent();
    }

    public void revokeHosts(UUID roomId) {
        jdbc.sql("UPDATE sessions SET revoked_at = ? WHERE room_id = ? AND role = 'HOST' AND revoked_at IS NULL")
                .param(time(clock.instant())).param(roomId).update();
    }

    private Optional<Session> find(String tokenHash, UUID roomId, Role role) {
        return jdbc.sql("""
                SELECT participant_id, audit_id FROM sessions
                WHERE token_hash = ? AND room_id = ? AND role = ? AND revoked_at IS NULL AND expires_at > ?""")
                .param(tokenHash).param(roomId).param(role.name()).param(time(clock.instant()))
                .query((rs, i) -> new Session(tokenHash, roomId, role, rs.getObject("participant_id", UUID.class),
                        rs.getObject("audit_id", UUID.class)))
                .optional();
    }

    private static String cookieName(Role role, String code) {
        return (role == Role.HOST ? HOST_COOKIE : PLAYER_COOKIE) + code;
    }
}
