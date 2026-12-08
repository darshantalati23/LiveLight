package app.livelight.session;

import java.util.Set;
import java.util.UUID;

/**
 * Who is asking, as proven by a room cookie.
 *
 * @param participantId set only for a player
 * @param auditId       who to name in the history: the account, the co-host or, for a guest host, this session.
 *                      Never the token or its hash
 * @param name          shown in the history
 * @param permissions   what a co-host may do. Empty for everyone else; a host needs none
 */
public record Session(String tokenHash, UUID roomId, Role role, UUID participantId, UUID auditId, String name, Set<Permission> permissions) {

    public enum Role { HOST, COHOST, PARTICIPANT }

    /** Separates one person's command ids from another's. */
    public String actor() {
        return switch (role) {
            case HOST -> "host";
            case COHOST -> "cohost " + auditId;
            case PARTICIPANT -> participantId.toString();
        };
    }

    public boolean organiser() {
        return role != Role.PARTICIPANT;
    }

    public boolean may(Permission permission) {
        return role == Role.HOST || permissions.contains(permission);
    }
}
