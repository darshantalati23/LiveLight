package app.livelight.session;

import java.util.UUID;

/** Who is asking, as proven by a cookie. `participantId` is null for a host. */
public record Session(String tokenHash, UUID roomId, Role role, UUID participantId, UUID auditId) {

    public enum Role { HOST, PARTICIPANT }

    /** Separates one person's command ids from another's. */
    public String actor() {
        return role == Role.HOST ? "host" : participantId.toString();
    }
}
