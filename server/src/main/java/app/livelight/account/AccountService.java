package app.livelight.account;

import static app.livelight.shared.Sql.instant;
import static app.livelight.shared.Sql.time;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.admin.PlatformSettings;
import app.livelight.live.RoomPublisher;
import app.livelight.session.Secrets;
import app.livelight.session.SessionService;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import app.livelight.shared.Settings;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Organiser accounts and their sign-ins. Bcrypt is slow on purpose, so it always
 * runs outside a transaction and never holds a database connection.
 */
@Service
public class AccountService {

    private static final String COOKIE = "ll_account";
    private static final Duration LIFE = Duration.ofDays(14);
    private static final Duration ADMIN_LIFE = Duration.ofHours(1);
    private static final Duration CODE_LIFE = Duration.ofDays(7);

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final PasswordEncoder passwords;
    private final SessionService sessions;
    private final RoomPublisher publisher;
    private final PlatformSettings platform;
    private final Settings settings;
    private final AuditLog audit;
    /** Compared when no such account exists, so the answer takes as long either way. */
    private final String decoyHash;

    AccountService(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, PasswordEncoder passwords, SessionService sessions,
                   RoomPublisher publisher, PlatformSettings platform, Settings settings, AuditLog audit) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.passwords = passwords;
        this.sessions = sessions;
        this.publisher = publisher;
        this.platform = platform;
        this.settings = settings;
        this.audit = audit;
        this.decoyHash = passwords.encode(Secrets.token());
    }

    // ---- Who is signed in ----

    public Optional<AccountSession> find(HttpServletRequest request) {
        return SessionService.cookieValue(request, COOKIE).flatMap(token -> jdbc.sql("""
                SELECT s.id, s.account_id, s.admin_until, a.email, a.name, a.admin
                FROM account_sessions s JOIN accounts a ON a.id = s.account_id
                WHERE s.token_hash = ? AND s.expires_at > ? AND NOT a.disabled""")
                .param(Secrets.sha256(token)).param(time(clock.instant()))
                .query((rs, i) -> new AccountSession(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class),
                        rs.getString("email"), rs.getString("name"), rs.getBoolean("admin"), instant(rs, "admin_until"))).optional());
    }

    public AccountSession require(HttpServletRequest request) {
        return find(request).orElseThrow(() -> new Rejection(RejectionCode.SIGNED_OUT));
    }

    /** Being an administrator is not enough: the password must have been entered again within the hour. */
    public AccountSession requireAdmin(HttpServletRequest request) {
        AccountSession session = require(request);
        // To everyone else the console does not exist.
        if (!session.admin()) throw new Rejection(RejectionCode.NOT_FOUND);
        if (session.adminUntil() == null || !session.adminUntil().isAfter(clock.instant())) throw new Rejection(RejectionCode.CONFIRM_PASSWORD);
        return session;
    }

    /**
     * Asked again inside the transaction that gives this sign-in a room. FOR SHARE makes a
     * sign-out happening at the same moment wait, and then take the new room session with it.
     */
    public void requireStillValid(AccountSession session) {
        jdbc.sql("SELECT id FROM account_sessions WHERE id = ? AND expires_at > ? FOR SHARE").param(session.id()).param(time(clock.instant()))
                .query(UUID.class).optional().orElseThrow(() -> new Rejection(RejectionCode.SIGNED_OUT));
    }

    // ---- Getting an account ----

    ResponseCookie register(String email, String name, String password, String code) {
        // Refused before the slow password hash, so strangers cannot use it to keep the server busy.
        if (platform.get().registration().equals("invite") && jdbc.sql("SELECT 1 FROM account_codes WHERE code_hash = ? AND account_id IS NULL")
                .param(Secrets.sha256(code == null ? "" : code)).query(Integer.class).optional().isEmpty()) throw new Rejection(RejectionCode.BAD_CODE);
        String hash = encode(password);
        return transaction.execute(tx -> {
            switch (platform.get().registration()) {
                case "open" -> { }
                case "invite" -> useCode(code, null);
                default -> throw new Rejection(RejectionCode.ACCOUNTS_CLOSED);
            }
            UUID id = insert(email, name, hash, false);
            audit.record(id, name.strip(), "account.registered", null, "");
            return issue(id);
        });
    }

    /** The first administrator. The code comes from the server's environment and does nothing once an administrator exists. */
    ResponseCookie setUpAdmin(String code, String email, String name, String password) {
        String expected = settings.adminSetupCode();
        if (expected == null || expected.length() < 20 || !MessageDigest.isEqual(utf8(expected), utf8(code)))
            throw new Rejection(RejectionCode.BAD_CODE);
        String hash = encode(password);
        return transaction.execute(tx -> {
            // The single settings row is the lock: two requests at once must not make two administrators.
            jdbc.sql("SELECT 1 FROM platform_settings FOR UPDATE").query(Integer.class).single();
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM accounts WHERE admin)").query(Boolean.class).single())
                throw new Rejection(RejectionCode.BAD_CODE);
            UUID id = insert(email, name, hash, true);
            audit.record(id, name.strip(), "admin.created", null, "First administrator, made with the setup code");
            return issue(id);
        });
    }

    private UUID insert(String email, String name, String passwordHash, boolean admin) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO accounts (id, email, name, password_hash, admin, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                    .param(id).param(plain(email)).param(name.strip()).param(passwordHash).param(admin).param(time(clock.instant())).update();
        } catch (DuplicateKeyException e) {
            throw new Rejection(RejectionCode.EMAIL_TAKEN);
        }
        return id;
    }

    // ---- Signing in and out ----

    private record Login(UUID id, String name, String hash, boolean disabled) {
    }

    /** Always a new token, so one planted in the browser before signing in is worth nothing. */
    ResponseCookie signIn(String email, String password, Optional<AccountSession> previous) {
        Optional<Login> account = byEmail(email);
        boolean matches = matches(password, account.map(Login::hash).orElse(decoyHash));
        if (!matches || account.isEmpty() || account.get().disabled()) throw new Rejection(RejectionCode.BAD_LOGIN);
        previous.ifPresent(this::signOut);
        return transaction.execute(tx -> {
            // The password may have changed, or the account been disabled, while bcrypt was running.
            boolean unchanged = jdbc.sql("SELECT password_hash = ? AND NOT disabled FROM accounts WHERE id = ? FOR SHARE")
                    .param(account.get().hash()).param(account.get().id()).query(Boolean.class).optional().orElse(false);
            if (!unchanged) throw new Rejection(RejectionCode.BAD_LOGIN);
            return issue(account.get().id());
        });
    }

    ResponseCookie signOut(AccountSession session) {
        transaction.executeWithoutResult(tx -> {
            // Every replica with a socket in these rooms checks it again once this commits.
            jdbc.sql("SELECT DISTINCT room_id FROM sessions WHERE account_session_id = ?").param(session.id()).query(UUID.class).list()
                    .forEach(publisher::accessChangedAfterCommit);
            // The room sessions this sign-in opened go with it, by foreign key.
            jdbc.sql("DELETE FROM account_sessions WHERE id = ?").param(session.id()).update();
        });
        return noCookie();
    }

    /** Starts an hour of administration. The token is replaced, because it is now worth more. */
    ResponseCookie confirmAdmin(AccountSession session, String password) {
        if (!session.admin()) throw new Rejection(RejectionCode.NOT_FOUND);
        checkPassword(session, password);
        String token = Secrets.token();
        transaction.executeWithoutResult(tx -> {
            int updated = jdbc.sql("UPDATE account_sessions SET token_hash = ?, admin_until = ? WHERE id = ?")
                    .param(Secrets.sha256(token)).param(time(clock.instant().plus(ADMIN_LIFE))).param(session.id()).update();
            if (updated == 0) throw new Rejection(RejectionCode.SIGNED_OUT);
            audit.record(session.accountId(), session.name(), "admin.signed_in", null, "");
        });
        return sessions.cookie(COOKIE, token, LIFE);
    }

    ResponseCookie changePassword(AccountSession session, String current, String replacement) {
        checkPassword(session, current);
        return replacePassword(session.accountId(), session.name(), encode(replacement), null);
    }

    ResponseCookie resetPassword(String code, String password) {
        Login holder = login("SELECT a.* FROM accounts a JOIN account_codes c ON c.account_id = a.id WHERE c.code_hash = ?", Secrets.sha256(code))
                .orElseThrow(() -> new Rejection(RejectionCode.BAD_CODE));
        return replacePassword(holder.id(), holder.name(), encode(password), code);
    }

    /** Ends every sign-in, and with it every room session those sign-ins opened. */
    private ResponseCookie replacePassword(UUID accountId, String name, String hash, String resetCode) {
        return transaction.execute(tx -> {
            openRooms(accountId).forEach(publisher::accessChangedAfterCommit);
            jdbc.sql("UPDATE accounts SET password_hash = ? WHERE id = ?").param(hash).param(accountId).update();
            if (resetCode != null) useCode(resetCode, accountId);
            jdbc.sql("DELETE FROM account_sessions WHERE account_id = ?").param(accountId).update();
            audit.record(accountId, name, resetCode == null ? "account.password_changed" : "account.password_reset", null, "");
            return issue(accountId);
        });
    }

    /** Deletes the account, its events and its templates. */
    ResponseCookie delete(AccountSession session, String password) {
        if (session.admin()) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "An administrator’s account can’t be deleted here");
        checkPassword(session, password);
        List<UUID> rooms = transaction.execute(tx -> {
            // The same rule as deleting one event. Locked, so none can start or be suspended meanwhile.
            List<UUID> owned = jdbc.sql("SELECT id FROM rooms WHERE owner_id = ? ORDER BY id FOR UPDATE").param(session.accountId()).query(UUID.class).list();
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM rooms WHERE owner_id = ? AND suspended)").param(session.accountId()).query(Boolean.class).single())
                throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "An administrator has suspended one of your events. Ask them first");
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM rooms WHERE owner_id = ? AND status = 'LIVE')").param(session.accountId()).query(Boolean.class).single())
                throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Finish your live events before deleting the account");
            jdbc.sql("DELETE FROM accounts WHERE id = ?").param(session.accountId()).update();
            audit.record(session.accountId(), "Deleted account", "account.deleted", null, owned.size() + " events deleted");
            // Their screens, on any replica, find the rooms gone.
            owned.forEach(publisher::accessChangedAfterCommit);
            return owned;
        });
        return noCookie();
    }

    // ---- For administrators ----

    public String createInvitation(AccountSession admin) {
        return transaction.execute(tx -> {
            audit.record(admin.accountId(), admin.name(), "account.invited", null, "");
            return insertCode(null);
        });
    }

    public String createPasswordReset(AccountSession admin, String email) {
        Login account = requireEmail(email);
        return transaction.execute(tx -> {
            jdbc.sql("DELETE FROM account_codes WHERE account_id = ?").param(account.id()).update();
            audit.record(admin.accountId(), admin.name(), "account.reset_created", null, "For " + account.name());
            return insertCode(account.id());
        });
    }

    public void setDisabled(AccountSession admin, String email, boolean disabled) {
        Login account = requireEmail(email);
        if (account.id().equals(admin.accountId())) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "You can’t disable your own account");
        transaction.executeWithoutResult(tx -> {
            if (disabled) openRooms(account.id()).forEach(publisher::accessChangedAfterCommit);
            jdbc.sql("UPDATE accounts SET disabled = ? WHERE id = ?").param(disabled).param(account.id()).update();
            if (disabled) jdbc.sql("DELETE FROM account_sessions WHERE account_id = ?").param(account.id()).update();
            audit.record(admin.accountId(), admin.name(), disabled ? "account.disabled" : "account.enabled", null, account.name());
        });
    }

    // ---- Helpers ----

    private ResponseCookie issue(UUID accountId) {
        String token = Secrets.token();
        Instant now = clock.instant();
        jdbc.sql("INSERT INTO account_sessions (id, token_hash, account_id, created_at, expires_at) VALUES (?, ?, ?, ?, ?)")
                .param(UUID.randomUUID()).param(Secrets.sha256(token)).param(accountId).param(time(now)).param(time(now.plus(LIFE))).update();
        return sessions.cookie(COOKIE, token, LIFE);
    }

    private ResponseCookie noCookie() {
        return sessions.cookie(COOKIE, "", Duration.ZERO);
    }

    private List<UUID> openRooms(UUID accountId) {
        return jdbc.sql("SELECT DISTINCT s.room_id FROM sessions s JOIN account_sessions x ON x.id = s.account_session_id WHERE x.account_id = ?")
                .param(accountId).query(UUID.class).list();
    }

    private Optional<Login> byEmail(String email) {
        return login("SELECT * FROM accounts WHERE email = ?", plain(email));
    }

    private Login requireEmail(String email) {
        return byEmail(email).orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "No account uses that email"));
    }

    private Optional<Login> login(String sql, Object value) {
        return jdbc.sql(sql).param(value).query((rs, i) -> new Login(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getString("password_hash"), rs.getBoolean("disabled"))).optional();
    }

    private void checkPassword(AccountSession session, String password) {
        Login account = byEmail(session.email()).orElseThrow(() -> new Rejection(RejectionCode.SIGNED_OUT));
        if (!matches(password, account.hash())) throw new Rejection(RejectionCode.BAD_LOGIN, "That isn’t your password");
    }

    private boolean matches(String password, String hash) {
        return utf8(password).length <= 72 && passwords.matches(password, hash);
    }

    private String encode(String password) {
        // Bcrypt reads at most 72 bytes. A longer password would be cut short without anyone noticing.
        if (password.codePointCount(0, password.length()) < 10 || utf8(password).length > 72)
            throw new Rejection(RejectionCode.INVALID, "Use a password of 10 to 72 characters");
        return passwords.encode(password);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String plain(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private String insertCode(UUID accountId) {
        String code = Secrets.token();
        jdbc.sql("INSERT INTO account_codes (code_hash, account_id, expires_at) VALUES (?, ?, ?)")
                .param(Secrets.sha256(code)).param(accountId).param(time(clock.instant().plus(CODE_LIFE))).update();
        return code;
    }

    /** Deleting is the check: of two people using one code at once, only one deletes the row. */
    private void useCode(String code, UUID accountId) {
        int used = code == null ? 0 : jdbc.sql("DELETE FROM account_codes WHERE code_hash = ? AND account_id IS NOT DISTINCT FROM ?::uuid AND expires_at > ?")
                .param(Secrets.sha256(code)).param(accountId).param(time(clock.instant())).update();
        if (used == 0) throw new Rejection(RejectionCode.BAD_CODE);
    }
}
