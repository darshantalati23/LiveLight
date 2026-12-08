package app.livelight.command;

import app.livelight.shared.RejectionCode;

/**
 * @param rejection null when the command was accepted
 * @param duplicate this command id was handled before, and this is the first answer again
 */
public record CommandResult(RejectionCode rejection, String detail, boolean duplicate, long roomVersion) {

    public boolean accepted() {
        return rejection == null;
    }

    public static CommandResult refused(RejectionCode code) {
        return new CommandResult(code, null, false, 0);
    }
}
