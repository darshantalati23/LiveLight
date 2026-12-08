package app.livelight.shared;

/** A request the rules refuse. Expected, so it carries no stack trace. */
public class Rejection extends RuntimeException {

    public final RejectionCode code;
    /** Optional sentence that is more specific than the code. */
    public final String detail;

    public Rejection(RejectionCode code) {
        this(code, null);
    }

    public Rejection(RejectionCode code, String detail) {
        super(code + (detail == null ? "" : ": " + detail), null, false, false);
        this.code = code;
        this.detail = detail;
    }
}
