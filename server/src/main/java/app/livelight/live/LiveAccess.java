package app.livelight.live;

import org.springframework.stereotype.Component;

import app.livelight.room.Room;
import app.livelight.room.RoomStore;
import app.livelight.session.Session;
import app.livelight.session.Session.Role;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import jakarta.servlet.http.HttpServletRequest;

/** Decides which view a request may have. Used by both the WebSocket and the REST snapshot. */
@Component
class LiveAccess {

    enum Audience { HOST, PARTICIPANT, DISPLAY, SPECTATOR }

    /** `session` is null for the public audiences, which therefore cannot send commands. */
    record Grant(Room room, Audience audience, Session session) {
    }

    private final RoomStore rooms;
    private final SessionService sessions;

    LiveAccess(RoomStore rooms, SessionService sessions) {
        this.rooms = rooms;
        this.sessions = sessions;
    }

    Grant check(HttpServletRequest request, String code, String role) {
        Room room = rooms.requireByCode(code);
        return switch (role == null ? "" : role) {
            case "host" -> new Grant(room, Audience.HOST, sessions.require(request, room, Role.HOST));
            case "participant" -> new Grant(room, Audience.PARTICIPANT, sessions.require(request, room, Role.PARTICIPANT));
            case "display" -> {
                // With spectators off, the big screen works only in the host's own browser.
                // Otherwise choosing "display" would be a way round that setting.
                if (!room.spectators() && sessions.find(request, room, Role.HOST).isEmpty()) throw new Rejection(RejectionCode.SPECTATORS_OFF);
                yield new Grant(room, Audience.DISPLAY, null);
            }
            case "spectator" -> {
                if (!room.spectators()) throw new Rejection(RejectionCode.SPECTATORS_OFF);
                yield new Grant(room, Audience.SPECTATOR, null);
            }
            default -> throw new Rejection(RejectionCode.INVALID, "Unknown role");
        };
    }
}
