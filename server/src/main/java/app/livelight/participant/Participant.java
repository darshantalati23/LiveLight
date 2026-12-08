package app.livelight.participant;

import java.util.UUID;

public record Participant(UUID id, String name, Status status, boolean ready, long joinedAt, UUID teamId) {

    public Participant(UUID id, String name, Status status, boolean ready, long joinedAt) {
        this(id, name, status, ready, joinedAt, null);
    }

    public enum Status { PENDING, ACTIVE, SUSPENDED, REMOVED }

    public boolean active() {
        return status == Status.ACTIVE;
    }

    /** Approved people compete, including those the host has suspended for now. */
    public boolean competing() {
        return status == Status.ACTIVE || status == Status.SUSPENDED;
    }
}
