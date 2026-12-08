package app.livelight.live;

import org.springframework.stereotype.Component;

import app.livelight.admin.PlatformSettings;
import app.livelight.room.Room;
import app.livelight.room.RoomStore;
import app.livelight.session.AttemptLimiter;
import app.livelight.session.Permission;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;

/** Decides which view a request may have. Used by both the WebSocket and the REST snapshot. */
@Component
class LiveAccess {

    enum Audience {
        HOST, COHOST, PARTICIPANT, DISPLAY, SPECTATOR;

        boolean organiser() {
            return this == HOST || this == COHOST;
        }
    }

    /**
     * `session` is null for the public audiences, which therefore cannot send commands.
     * `organisers` is true for their desks, and for a big screen opened in one of their browsers.
     */
    record Grant(Room room, Audience audience, Session session, boolean organisers) {
    }

    private final RoomStore rooms;
    private final SessionService sessions;
    private final PlatformSettings platform;
    private final AttemptLimiter limiter;

    LiveAccess(RoomStore rooms, SessionService sessions, PlatformSettings platform, AttemptLimiter limiter) {
        this.platform = platform;
        this.limiter = limiter;
        this.rooms = rooms;
        this.sessions = sessions;
    }

    Grant check(HttpServletRequest request, String code, String role) {
        // High enough for a whole hall that shares one address and is reconnecting.
        String address = limiter.address(request);
        limiter.begin("open a live screen", address, 5_000);
        AttemptLimiter.Try miss = limiter.begin("unknown room code", address, 300);
        Room room = rooms.requireByCode(code);
        miss.succeeded();
        return switch (role == null ? "" : role) {
            case "host" -> new Grant(room, Audience.HOST, sessions.require(request, room, Role.HOST), true);
            case "cohost" -> new Grant(room, Audience.COHOST, sessions.require(request, room, Role.COHOST), true);
            case "participant" -> new Grant(room, Audience.PARTICIPANT, sessions.require(request, room, Role.PARTICIPANT), false);
            case "display" -> {
                boolean organisers = sessions.find(request, room, Role.HOST).isPresent()
                        || sessions.find(request, room, Role.COHOST).filter(s -> s.may(Permission.DISPLAY)).isPresent();
                // With spectators off, the big screen works only in an organiser's own browser.
                // Otherwise choosing "display" would be a way round that setting.
                if (!organisers && !room.spectators()) throw new Rejection(RejectionCode.SPECTATORS_OFF);
                yield new Grant(room, Audience.DISPLAY, null, organisers);
            }
            case "spectator" -> {
                if (!room.spectators() || !platform.get().spectators()) throw new Rejection(RejectionCode.SPECTATORS_OFF);
                yield new Grant(room, Audience.SPECTATOR, null, false);
            }
            default -> throw new Rejection(RejectionCode.INVALID, "Unknown role");
        };
    }
}
