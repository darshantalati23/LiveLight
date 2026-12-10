package app.livelight.crew;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import app.livelight.account.AccountService;
import app.livelight.room.Room;
import app.livelight.session.Permission;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;

/** Who may read a room's private pages over REST: its host, the account that owns it, or a co-host with the permission. */
@Component
public class Organisers {

    private final SessionService sessions;
    private final AccountService accounts;

    Organisers(SessionService sessions, AccountService accounts) {
        this.sessions = sessions;
        this.accounts = accounts;
    }

    /** Returns an id to count this person's requests by. */
    public UUID require(HttpServletRequest request, Room room, Permission permission) {
        return requireAny(request, room, Set.of(permission));
    }

    /** As require, for a co-host holding any one of `permissions`. */
    public UUID requireAny(HttpServletRequest request, Room room, Set<Permission> permissions) {
        Optional<Session> host = sessions.find(request, room, Role.HOST);
        if (host.isPresent()) return host.get().auditId();
        if (room.ownerId() != null) {
            var account = accounts.find(request);
            if (account.isPresent() && account.get().accountId().equals(room.ownerId())) return room.ownerId();
        }
        Session cohost = sessions.require(request, room, Role.COHOST);
        if (permissions.stream().noneMatch(cohost::may))
            // The first in declaration order, so the message is the same on every replica.
            throw new Rejection(RejectionCode.FORBIDDEN, "You can’t " + permissions.stream().sorted().findFirst().orElseThrow().meaning + " in this event");
        return cohost.auditId();
    }
}
