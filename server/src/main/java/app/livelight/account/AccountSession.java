package app.livelight.account;

import java.time.Instant;
import java.util.UUID;

/** Someone signed in to an account, as proven by the account cookie. Says nothing about any room. */
public record AccountSession(UUID id, UUID accountId, String email, String name, boolean admin, Instant adminUntil) {
}
