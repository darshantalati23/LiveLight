package app.livelight.room;

import java.time.Instant;
import java.util.UUID;

/**
 * One change being made to a locked room. `now` is read after the lock was
 * taken, so times within a room never run backwards.
 *
 * @param hostAuditId the organiser responsible, or null for players and the system
 * @param action      what is being done, in a form that programs can read. Usually the command's type
 */
public record Change(Room room, Instant now, UUID commandId, String by, UUID hostAuditId, String action) {

    /** Something no organiser did. */
    public Change(Room room, Instant now, String by, String action) {
        this(room, now, null, by, null, action);
    }
}
