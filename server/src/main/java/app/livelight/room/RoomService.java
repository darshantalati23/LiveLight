package app.livelight.room;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.live.RoomPublisher;
import app.livelight.participant.DisplayName;
import app.livelight.participant.ParticipantService;
import app.livelight.session.Secrets;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** Getting into a room: creating it, joining it, and getting back in as its host. */
@Service
class RoomService {

    record Created(String code, String recoveryKey, ResponseCookie cookie) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final PasswordEncoder passwords;
    private final RoomStore rooms;
    private final ParticipantService participants;
    private final SessionService sessions;
    private final RoomPublisher publisher;

    RoomService(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, PasswordEncoder passwords, RoomStore rooms,
                ParticipantService participants, SessionService sessions, RoomPublisher publisher) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.passwords = passwords;
        this.rooms = rooms;
        this.participants = participants;
        this.sessions = sessions;
        this.publisher = publisher;
    }

    Created create(RoomController.CreateRequest request) {
        String key = Secrets.recoveryKey();
        String keyHash = passwords.encode(plain(key));
        String passcodeHash = request.passcode().isBlank() ? null : passwords.encode(request.passcode().strip());
        // Ten million codes, so a clash is rare. Each try needs its own transaction,
        // because a failed INSERT ends the one it happened in.
        for (int tries = 0; ; tries++) {
            String code = Secrets.letters(5);
            try {
                return transaction.execute(tx -> new Created(code, key, insert(code, request, keyHash, passcodeHash)));
            } catch (DuplicateKeyException e) {
                if (tries == 10) throw e;
            }
        }
    }

    private ResponseCookie insert(String code, RoomController.CreateRequest q, String keyHash, String passcodeHash) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO rooms (id, code, name, capacity, late_join, require_approval, passcode_hash, leaderboard, spectators,
                                   question_seconds, answer_seconds, recovery_key_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .param(id).param(code).param(q.name().strip()).param(q.capacity()).param(q.lateJoin()).param(q.requireApproval())
                .param(passcodeHash).param(q.leaderboard()).param(q.spectators()).param(q.questionSeconds()).param(q.answerSeconds())
                .param(keyHash).param(time(now)).param(time(now.plus(RoomStore.RETENTION))).update();
        jdbc.sql("""
                INSERT INTO stages (id, room_id, ordinal, name, questions, points_correct, points_incorrect, points_partial)
                VALUES (?, ?, 1, 'Main round', ?, ?, ?, ?)""")
                .param(UUID.randomUUID()).param(id).param(q.questions())
                .param(q.scoring().correct()).param(q.scoring().incorrect()).param(q.scoring().partial()).update();
        return sessions.issue(rooms.get(id), Role.HOST, null);
    }

    /** Bcrypt is slow on purpose, so it runs before the room is locked. */
    boolean passcodeMatches(Room room, String passcode) {
        return room.passcodeHash() == null || passwords.matches(passcode == null ? "" : passcode.strip(), room.passcodeHash());
    }

    ResponseCookie join(Room room, String name) {
        DisplayName displayName = DisplayName.of(name);
        return transaction.execute(tx -> {
            Change change = new Change(rooms.lock(room.id()), clock.instant(), null, "System");
            publisher.publishAfterCommit(room.id());
            return sessions.issue(change.room(), Role.PARTICIPANT, participants.join(change, displayName));
        });
    }

    /** Whoever holds the key takes over: every earlier host session ends. */
    ResponseCookie recover(Room room, String key) {
        if (!passwords.matches(plain(key), room.recoveryKeyHash())) throw new Rejection(RejectionCode.BAD_RECOVERY_KEY);
        ResponseCookie cookie = transaction.execute(tx -> {
            // The lock makes two recoveries at once end with one host, not two.
            Room locked = rooms.lock(room.id());
            if (!locked.recoveryKeyHash().equals(room.recoveryKeyHash())) throw new Rejection(RejectionCode.BAD_RECOVERY_KEY);
            sessions.revokeHosts(room.id());
            return sessions.issue(locked, Role.HOST, null);
        });
        publisher.disconnectHosts(room.id());
        return cookie;
    }

    String replaceRecoveryKey(Session host) {
        String key = Secrets.recoveryKey();
        String hash = passwords.encode(plain(key));
        transaction.executeWithoutResult(tx -> {
            rooms.lock(host.roomId());
            // Asked again under the lock: a host who was replaced a moment ago must not get the new key.
            if (!sessions.stillValid(host)) throw new Rejection(RejectionCode.UNAUTHORIZED);
            jdbc.sql("UPDATE rooms SET recovery_key_hash = ? WHERE id = ?").param(hash).param(host.roomId()).update();
        });
        return key;
    }

    /** People type keys with or without the dashes, in either case. */
    private static String plain(String key) {
        return key.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** Retention. Everything that belongs to a room goes with it. */
    @Scheduled(initialDelay = 60_000, fixedRate = 3_600_000)
    void deleteExpired() {
        Instant now = clock.instant();
        jdbc.sql("DELETE FROM rooms WHERE expires_at < ?").param(time(now)).update();
        jdbc.sql("DELETE FROM processed_commands WHERE created_at < ?").param(time(now.minus(Duration.ofDays(1)))).update();
    }
}
