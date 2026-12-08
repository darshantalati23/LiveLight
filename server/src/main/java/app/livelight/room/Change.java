package app.livelight.room;

import java.time.Instant;
import java.util.UUID;

/**
 * One change being made to a locked room. `now` is read after the lock was
 * taken, so times within a room never run backwards.
 */
public record Change(Room room, Instant now, UUID commandId, String by, UUID hostAuditId) {
    public Change(Room room, Instant now, UUID commandId, String by) {
        this(room, now, commandId, by, null);
    }
}
