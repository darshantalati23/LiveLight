package app.livelight.session;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import app.livelight.shared.Settings;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Counts tries per address within the current minute. In memory, so a restart
 * forgets them. The limits are high because a whole hall often shares one address.
 */
@Component
public class AttemptLimiter {

    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Settings settings;

    AttemptLimiter(Clock clock, Settings settings) {
        this.clock = clock;
        this.settings = settings;
    }

    /**
     * Counts this try and refuses it when over the limit. Counting first, rather
     * than after a failure, stops many guesses sent at the same moment.
     */
    public Try begin(HttpServletRequest request, String action, int perMinute) {
        String key = clock.millis() / 60_000 + "|" + action + "|" + address(request);
        if (counts.merge(key, 1, Integer::sum) > perMinute) throw new Rejection(RejectionCode.RATE_LIMITED);
        return () -> counts.computeIfPresent(key, (k, n) -> n - 1);
    }

    /** Call when the try was legitimate, so it does not count. */
    public interface Try {
        void succeeded();
    }

    @Scheduled(fixedRate = 300_000)
    void forgetOldMinutes() {
        String current = clock.millis() / 60_000 + "|";
        counts.keySet().removeIf(key -> !key.startsWith(current));
    }

    /** X-Real-IP can be forged unless our own proxy is the only way in. */
    private String address(HttpServletRequest request) {
        String forwarded = settings.behindProxy() ? request.getHeader("X-Real-IP") : null;
        return forwarded == null ? request.getRemoteAddr() : forwarded;
    }
}
