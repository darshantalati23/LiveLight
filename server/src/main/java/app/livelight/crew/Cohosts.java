package app.livelight.crew;

import static app.livelight.shared.Sql.time;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import app.livelight.live.RoomPublisher;
import app.livelight.participant.DisplayName;
import app.livelight.room.Change;
import app.livelight.room.Room;
import app.livelight.room.RoomEvents;
import app.livelight.room.RoomEvents.Kind;
import app.livelight.room.RoomStore;
import app.livelight.session.Permission;
import app.livelight.session.Secrets;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.AuditLog;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/**
 * People the host has asked to help. Every change takes the room lock, as live
 * commands do, so a command is either finished before a revocation or refused after it.
 */
@Service
public class Cohosts {

    private static final Duration INVITE_LIFE = Duration.ofHours(24);
    private static final int MAX_COHOSTS = 20;

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final RoomStore rooms;
    private final RoomEvents events;
    private final SessionService sessions;
    private final RoomPublisher publisher;
    private final AuditLog audit;

    Cohosts(JdbcClient jdbc, TransactionTemplate transaction, Clock clock, RoomStore rooms, RoomEvents events,
            SessionService sessions, RoomPublisher publisher, AuditLog audit) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.rooms = rooms;
        this.events = events;
        this.sessions = sessions;
        this.publisher = publisher;
        this.audit = audit;
    }

    /** Returns the invitation token. Only its hash is kept, so this is the one time anyone can see it. */
    String invite(Session host, String rawName, String role, Set<Permission> permissions) {
        String name = DisplayName.of(rawName).text();
        String token = Secrets.token();
        change(host, "cohost.invited", name, change -> {
            UUID room = change.room().id();
            if (jdbc.sql("SELECT count(*) FROM cohosts WHERE room_id = ? AND revoked_at IS NULL").param(room).query(Integer.class).single() >= MAX_COHOSTS)
                throw new Rejection(RejectionCode.NOT_ALLOWED_NOW, "A room can have " + MAX_COHOSTS + " co-hosts");
            jdbc.sql("""
                    INSERT INTO cohosts (id, room_id, name, role, permissions, invite_hash, invite_expires_at, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                    .param(UUID.randomUUID()).param(room).param(name).param(role).param(keys(permissions)).param(Secrets.sha256(token))
                    .param(time(change.now().plus(INVITE_LIFE))).param(time(change.now())).update();
            return name + " invited to help";
        });
        return token;
    }

    /** A new link for the same person, for example on another device. Their old device is signed out. */
    String inviteAgain(Session host, UUID id) {
        String token = Secrets.token();
        change(host, "cohost.invited", null, change -> {
            String name = update(change, id, "invite_hash = ?, invite_expires_at = ?, accepted_at = NULL",
                    Secrets.sha256(token), time(change.now().plus(INVITE_LIFE)));
            jdbc.sql("DELETE FROM sessions WHERE cohost_id = ?").param(id).update();
            return name + " sent a new invitation";
        });
        return token;
    }

    void setPermissions(Session host, UUID id, String role, Set<Permission> permissions) {
        change(host, "cohost.permissions", String.join(", ", keys(permissions)), change ->
                update(change, id, "role = ?, permissions = ?", role, keys(permissions)) + "’s permissions changed");
    }

    void revoke(Session host, UUID id) {
        change(host, "cohost.revoked", null, change ->
                update(change, id, "invite_hash = NULL, revoked_at = ?", time(change.now())) + " can no longer help run the event");
    }

    /** Uses up the invitation. Of two people with the same link, the second finds no row to update. */
    ResponseCookie accept(Room room, String token) {
        return transaction.execute(tx -> {
            Change change = new Change(rooms.lock(room.id()), clock.instant(), "System", "cohost.accepted");
            record Accepted(UUID id, String name) { }
            Accepted cohost = jdbc.sql("""
                    UPDATE cohosts SET invite_hash = NULL, accepted_at = ?
                    WHERE room_id = ? AND invite_hash = ? AND invite_expires_at > ? AND revoked_at IS NULL RETURNING id, name""")
                    .param(time(change.now())).param(room.id()).param(Secrets.sha256(token)).param(time(change.now()))
                    .query((rs, i) -> new Accepted(rs.getObject("id", UUID.class), rs.getString("name"))).optional()
                    .orElseThrow(() -> new Rejection(RejectionCode.BAD_INVITATION));
            events.append(change, Kind.PEOPLE, cohost.name() + " joined as a co-host");
            audit.record(cohost.id(), cohost.name(), "cohost.accepted", room.code(), "");
            publisher.publishAfterCommit(room.id());
            return sessions.issueCohost(change.room(), cohost.id());
        });
    }

    private interface Edit {
        /** Returns the line for the room's history. */
        String apply(Change change);
    }

    private void change(Session host, String action, String detail, Edit edit) {
        transaction.executeWithoutResult(tx -> {
            Room room = rooms.lock(host.roomId());
            // Asked again under the lock: the host may have been replaced a moment ago.
            if (!sessions.stillValid(host)) throw new Rejection(RejectionCode.UNAUTHORIZED);
            String line = edit.apply(new Change(room, clock.instant(), null, "Host", host.auditId(), action));
            events.append(new Change(room, clock.instant(), null, "Host", host.auditId(), action), Kind.PEOPLE, line);
            audit.record(host.auditId(), "Host", action, room.code(), detail == null ? line : detail);
            publisher.publishAfterCommit(room.id());
        });
        // Closes the connection of anyone whose access has just ended.
        publisher.disconnectRevoked(host.roomId());
    }

    /** `assignments` is always a constant from this class. Returns the co-host's name. */
    private String update(Change change, UUID id, String assignments, Object... values) {
        var statement = jdbc.sql("UPDATE cohosts SET " + assignments + " WHERE id = ? AND room_id = ? AND revoked_at IS NULL RETURNING name");
        for (Object value : values) statement = statement.param(value);
        return statement.param(id).param(change.room().id()).query(String.class).optional()
                .orElseThrow(() -> new Rejection(RejectionCode.NOT_FOUND, "That co-host is no longer in this room"));
    }

    private static String[] keys(Set<Permission> permissions) {
        return permissions.stream().sorted().map(Permission::key).toArray(String[]::new);
    }
}
