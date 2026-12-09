package app.livelight.room;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.account.AccountService;
import app.livelight.account.AccountSession;
import app.livelight.admin.PlatformSettings;
import app.livelight.live.RoomPublisher;
import app.livelight.participant.DisplayName;
import app.livelight.participant.ParticipantService;
import app.livelight.participant.TeamService;
import app.livelight.session.Secrets;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Jobs;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** Getting into a room: creating it, joining it, and getting back in as its host. */
@Service
class RoomService {

    private static final Logger log = LoggerFactory.getLogger(RoomService.class);

    record Created(String code, String recoveryKey, ResponseCookie cookie) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    /**
     * Cheap on purpose. Every player checks the passcode while joining, and 500 slow checks
     * would hold up buzzes on a small server. Guessing is stopped by the attempt limits.
     */
    private static final PasswordEncoder PASSCODES = new BCryptPasswordEncoder(6);
    private final PasswordEncoder passwords;
    private final RoomStore rooms;
    private final ParticipantService participants;
    private final SessionService sessions;
    private final RoomPublisher publisher;
    private final StageService stages;
    private final TeamService teams;
    private final AccountService accounts;
    private final PlatformSettings platform;
    private final Jobs jobs;
    private final RoomEvents events;
    private final AuditLog audit;

    RoomService(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, PasswordEncoder passwords, RoomStore rooms,
                ParticipantService participants, SessionService sessions, RoomPublisher publisher, StageService stages, TeamService teams,
                AccountService accounts, PlatformSettings platform, RoomEvents events, AuditLog audit, Jobs jobs) {
        this.jobs = jobs;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.passwords = passwords;
        this.rooms = rooms;
        this.participants = participants;
        this.sessions = sessions;
        this.publisher = publisher;
        this.stages = stages;
        this.teams = teams;
        this.accounts = accounts;
        this.platform = platform;
        this.events = events;
        this.audit = audit;
    }

    /** @param account whoever is signed in and will own the room, or null for a guest */
    Created create(RoomSetup request, AccountSession account) {
        PlatformSettings.Values limits = platform.get();
        if (limits.maintenance()) throw new Rejection(RejectionCode.MAINTENANCE);
        if (account == null && !limits.guestRooms()) throw new Rejection(RejectionCode.GUESTS_OFF);
        if (request.capacity() > limits.maxCapacity())
            throw new Rejection(RejectionCode.INVALID, "A room can hold up to " + limits.maxCapacity() + " people here");
        // Not exact when many rooms are created at once. It protects the server; it is not a rule of the game.
        if (jdbc.sql("SELECT count(*) FROM rooms WHERE status <> 'FINISHED' AND active_at > ?").param(time(clock.instant().minus(Duration.ofDays(1))))
                .query(Integer.class).single() >= limits.maxActiveRooms())
            throw new Rejection(RejectionCode.RATE_LIMITED, "LiveLight is at its limit of running events");
        int days = account == null ? limits.guestRetentionDays() : limits.ownerRetentionDays();
        String key = Secrets.recoveryKey();
        String keyHash = passwords.encode(plain(key));
        String passcodeHash = request.passcode().isBlank() ? null : PASSCODES.encode(request.passcode().strip());
        // Ten million codes, so a clash is rare. Each try needs its own transaction,
        // because a failed INSERT ends the one it happened in.
        for (int tries = 0; ; tries++) {
            String code = Secrets.letters(5);
            try {
                return transaction.execute(tx -> new Created(code, key, insert(code, request, keyHash, passcodeHash, account, days)));
            } catch (DuplicateKeyException e) {
                if (tries == 10) throw e;
            }
        }
    }

    private ResponseCookie insert(String code, RoomSetup q, String keyHash, String passcodeHash, AccountSession account, int days) {
        if (account != null) accounts.requireStillValid(account);
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO rooms (id, code, name, capacity, late_join, require_approval, passcode_hash, leaderboard, spectators,
                                   question_seconds, answer_seconds, recovery_key_hash, created_at, active_at, expires_at, participation,
                                   self_select_teams, owner_id, retention_days)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(id).param(code).param(q.name().strip()).param(q.capacity()).param(q.lateJoin()).param(q.requireApproval())
                .param(passcodeHash).param(q.leaderboard()).param(q.spectators()).param(q.questionSeconds()).param(q.answerSeconds())
                .param(keyHash).param(time(now)).param(time(now)).param(time(now.plus(Duration.ofDays(days))))
                .param(q.participation() == null ? "individual" : q.participation())
                .param("team".equals(q.participation()) && Boolean.TRUE.equals(q.selfSelectTeams()))
                .param(account == null ? null : account.accountId()).param(days).update();
        if (q.stages() == null || q.stages().isEmpty()) {
            stages.insert(id, 1, new StageService.Rules("Main round", "classic", "any", q.questions(),
                    q.scoring().correct(), q.scoring().incorrect(), q.scoring().partial(), 750, 0));
        } else {
            int ordinal = 1;
            for (var stage : q.stages()) {
                stages.insert(id, ordinal++, new StageService.Rules(stage.name().strip(), stage.mode(), stage.teamPolicy(),
                        stage.questions(), stage.scoring().correct(), stage.scoring().incorrect(), stage.scoring().partial(),
                        stage.captureMs(), stage.qualifyCount()));
            }
        }
        Room room = rooms.get(id);
        Change creation = new Change(room, now, null, "Host", account == null ? null : account.accountId(), "room.created");
        events.append(creation, RoomEvents.Kind.EVENT, "Event created");
        if (room.teamPlay() && q.teamNames() != null) {
            for (String name : q.teamNames()) teams.save(creation, null, DisplayName.of(name));
        }
        return sessions.issueHost(room, account == null ? null : account.id());
    }

    RoomSetup setup(Room room) {
        return RoomSetup.of(room, rooms.stages(room.id()), teams.all(room.id()).stream().map(TeamService.Team::name).toList());
    }

    /** Bcrypt is slow on purpose, so it runs before the room is locked. */
    boolean passcodeMatches(Room room, String passcode) {
        return room.passcodeHash() == null || passwords.matches(passcode == null ? "" : passcode.strip(), room.passcodeHash());
    }

    ResponseCookie join(Room room, String name) {
        DisplayName displayName = DisplayName.of(name);
        return transaction.execute(tx -> {
            Change change = new Change(rooms.lock(room.id()), clock.instant(), "System", "join");
            publisher.publishAfterCommit(room.id());
            return sessions.issuePlayer(change.room(), participants.join(change, displayName));
        });
    }

    /** Whoever holds the key takes over: every earlier host session ends. */
    ResponseCookie recover(Room room, String key) {
        if (!passwords.matches(plain(key), room.recoveryKeyHash())) throw new Rejection(RejectionCode.BAD_RECOVERY_KEY);
        ResponseCookie cookie = transaction.execute(tx -> {
            // The lock makes two recoveries at once end with one host, not two.
            Room locked = rooms.lock(room.id());
            if (!locked.recoveryKeyHash().equals(room.recoveryKeyHash())) throw new Rejection(RejectionCode.BAD_RECOVERY_KEY);
            sessions.revokeHosts(room.id(), null);
            record(locked, null, "host.recovered", "Host access recovered with the key");
            // The old host's desk may be open on any replica.
            publisher.accessChangedAfterCommit(room.id());
            return sessions.issueHost(locked, null);
        });
        return cookie;
    }

    /**
     * Opens an owned room from any device. The account always wins: a host who got in
     * another way, such as with a leaked recovery key, is signed out.
     */
    ResponseCookie open(Room room, AccountSession account) {
        ResponseCookie cookie = transaction.execute(tx -> {
            Room locked = rooms.lock(room.id());
            accounts.requireStillValid(account);
            if (!account.accountId().equals(locked.ownerId())) throw new Rejection(RejectionCode.NOT_FOUND);
            jdbc.sql("""
                    UPDATE sessions SET revoked_at = ? WHERE room_id = ? AND role = 'HOST' AND revoked_at IS NULL AND (account_session_id IS NULL
                           OR account_session_id NOT IN (SELECT id FROM account_sessions WHERE account_id = ?))""")
                    .param(time(clock.instant())).param(room.id()).param(account.accountId()).update();
            publisher.accessChangedAfterCommit(room.id());
            return sessions.issueHost(locked, account.id());
        });
        return cookie;
    }

    /** Gives a guest room an owner. There is no way to change an owner afterwards. */
    void claim(Session host, AccountSession account) {
        transaction.executeWithoutResult(tx -> {
            Room room = rooms.lock(host.roomId());
            // Both proofs are checked again under the lock, so a recovery or a sign-out at this moment cannot slip past.
            if (!sessions.stillValid(host)) throw new Rejection(RejectionCode.UNAUTHORIZED);
            accounts.requireStillValid(account);
            if (account.accountId().equals(room.ownerId())) throw new Rejection(RejectionCode.ALREADY_DONE, "This event is already in your account");
            if (room.ownerId() != null) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "This event belongs to another account");
            jdbc.sql("UPDATE rooms SET owner_id = ?, retention_days = ? WHERE id = ?")
                    .param(account.accountId()).param(platform.get().ownerRetentionDays()).param(room.id()).update();
            sessions.revokeHosts(room.id(), host.tokenHash());
            jdbc.sql("UPDATE sessions SET account_session_id = ? WHERE token_hash = ?").param(account.id()).param(host.tokenHash()).update();
            record(room, account, "room.claimed", "Event saved to an account");
            publisher.accessChangedAfterCommit(room.id());
        });
    }

    /** Removes an event and everything in it, for good. */
    void delete(Room room, AccountSession account) {
        transaction.executeWithoutResult(tx -> {
            Room locked = rooms.lock(room.id());
            if (!account.accountId().equals(locked.ownerId())) throw new Rejection(RejectionCode.NOT_FOUND);
            if (locked.status() == Room.Status.LIVE) throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "Finish the event before deleting it");
            if (locked.suspended()) throw new Rejection(RejectionCode.SUSPENDED);
            jdbc.sql("DELETE FROM rooms WHERE id = ?").param(room.id()).update();
            audit.record(account.accountId(), account.name(), "room.deleted", room.code(), "");
            // Every replica finds no room any more and lets its open screens go.
            publisher.publishAfterCommit(room.id());
        });
    }

    /** One line in the room's history and one in the audit log. */
    private void record(Room room, AccountSession account, String action, String text) {
        UUID actor = account == null ? null : account.accountId();
        events.append(new Change(room, clock.instant(), null, "Host", actor, action), RoomEvents.Kind.EVENT, text);
        audit.record(actor, account == null ? "Host" : account.name(), action, room.code(), "");
    }

    String replaceRecoveryKey(Session host) {
        String key = Secrets.recoveryKey();
        String hash = passwords.encode(plain(key));
        transaction.executeWithoutResult(tx -> {
            Room room = rooms.lock(host.roomId());
            // Asked again under the lock: a host who was replaced a moment ago must not get the new key.
            if (!sessions.stillValid(host)) throw new Rejection(RejectionCode.UNAUTHORIZED);
            jdbc.sql("UPDATE rooms SET recovery_key_hash = ? WHERE id = ?").param(hash).param(host.roomId()).update();
            audit.record(host.auditId(), "Host", "host.key_replaced", room.code(), "");
        });
        return key;
    }

    /** People type keys with or without the dashes, in either case. */
    private static String plain(String key) {
        return key.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** Retention. Everything that belongs to a room goes with it. See docs/security-model.md for the periods. */
    @Scheduled(initialDelay = 60_000, fixedRate = 3_600_000)
    void deleteExpired() {
        // Every replica wakes up for this; the first to claim it does the work for the hour.
        if (!jobs.claim("clean-up", Duration.ofMinutes(50))) return;
        deleteOlder("DELETE FROM rooms WHERE expires_at < ?", 0);
        deleteOlder("DELETE FROM processed_commands WHERE created_at < ?", 1);
        deleteOlder("DELETE FROM sessions WHERE expires_at < ?", 0);
        deleteOlder("DELETE FROM sessions WHERE revoked_at < ?", 1);
        deleteOlder("DELETE FROM account_sessions WHERE expires_at < ?", 0);
        deleteOlder("DELETE FROM account_codes WHERE expires_at < ?", 0);
        deleteOlder("UPDATE cohosts SET invite_hash = NULL WHERE invite_expires_at < ? AND invite_hash IS NOT NULL", 0);
        deleteOlder("DELETE FROM audit_log WHERE at < ?", 365);
    }

    /** One failing statement must not stop the others. */
    private void deleteOlder(String sql, int days) {
        try {
            jdbc.sql(sql).param(time(clock.instant().minus(Duration.ofDays(days)))).update();
        } catch (DataAccessException e) {
            log.error("Clean-up failed: {}", sql, e);
        }
    }
}
