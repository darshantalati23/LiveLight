package app.livelight.session;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** What a host can let a co-host do. `CommandGateway` says which commands each one covers. */
public enum Permission {
    ROUNDS("run rounds"),
    ADJUDICATE("judge answers"),
    AWARD("award points"),
    CORRECT("correct scores"),
    PARTICIPANTS("manage players"),
    TEAMS("manage teams"),
    DISPLAY("control the big screen"),
    HISTORY("see reports and history"),
    SETTINGS("change stages");

    /** Anyone holding one of these has to see the scores, even while they are hidden from the room. */
    public static final Set<Permission> SEES_SCORES = Set.of(ADJUDICATE, AWARD, CORRECT, HISTORY);

    public final String meaning;

    Permission(String meaning) {
        this.meaning = meaning;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Set<Permission> of(List<String> keys) {
        Set<Permission> found = Arrays.stream(values()).filter(p -> keys.contains(p.key())).collect(Collectors.toUnmodifiableSet());
        if (found.isEmpty() || found.size() != Set.copyOf(keys).size()) throw new Rejection(RejectionCode.INVALID, "Choose at least one known permission");
        return found;
    }
}
