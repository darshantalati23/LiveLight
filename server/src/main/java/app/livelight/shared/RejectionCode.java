package app.livelight.shared;

/** Every reason a request can be refused. The frontend turns these into sentences. */
public enum RejectionCode {
    INVALID(400),
    NAME_INVALID(400),
    UNAUTHORIZED(401),
    /** No account is signed in. UNAUTHORIZED is about rooms. */
    SIGNED_OUT(401),
    BAD_LOGIN(403),
    /** A co-host without the permission. */
    FORBIDDEN(403),
    /** Administration needs the password again. */
    CONFIRM_PASSWORD(403),
    BAD_CODE(403),
    BAD_INVITATION(403),
    ACCOUNTS_CLOSED(403),
    GUESTS_OFF(403),
    BAD_PASSCODE(403),
    BAD_RECOVERY_KEY(403),
    BAD_ORIGIN(403),
    REMOVED(403),
    SPECTATORS_OFF(403),
    SUSPENDED(403),
    NOT_FOUND(404),
    EMAIL_TAKEN(409),
    ROOM_FULL(409),
    REGISTRATION_CLOSED(409),
    NAME_TAKEN(409),
    FINISHED(409),
    NOT_ELIGIBLE(409),
    STALE_ROUND(409),
    BUZZER_CLOSED(409),
    BEATEN(409),
    PAUSED(409),
    ALREADY_DONE(409),
    NO_ELIGIBLE(409),
    NOT_ALLOWED_NOW(409),
    COMMAND_ID_CONFLICT(409),
    RATE_LIMITED(429),
    SERVER_ERROR(500),
    MAINTENANCE(503),
    SERVICE_UNAVAILABLE(503);

    public final int httpStatus;

    RejectionCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }
}
