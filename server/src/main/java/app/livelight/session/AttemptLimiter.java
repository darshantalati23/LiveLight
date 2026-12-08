package app.livelight.session;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import app.livelight.shared.Settings;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Counts tries within the current minute. Guesses are limited tightly. Ordinary
 * traffic is not limited tightly per address, because a whole hall often shares one.
 * In memory, so a restart forgets the counts. See docs/adr/0018.
 */
@Component
public class AttemptLimiter {

    private static final int MAX_KEYS = 100_000;
    private static final int MAX_REFUSAL_LINES = 200;

    /** How often a rule refused someone in one minute. Holds no addresses. */
    public record Refusals(long minute, String action, int count) {
    }

    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Map<String, Refusals> refusals = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Refusals> eldest) {
            return size() > MAX_REFUSAL_LINES;
        }
    };
    private final Clock clock;
    private final Settings settings;

    AttemptLimiter(Clock clock, Settings settings) {
        this.clock = clock;
        this.settings = settings;
    }

    /**
     * Counts this try and refuses it when over the limit. Counting first, rather
     * than after a failure, stops many guesses sent at the same moment.
     *
     * @param subject whoever or whatever is being limited: an address, a room, a session
     */
    public Try begin(String action, String subject, int perMinute) {
        long minute = clock.millis() / 60_000;
        String key = minute + "|" + action + "|" + subject;
        // A flood from very many addresses must not fill the memory, and must not switch the
        // limits off either. Until the minute ends, newcomers share one count per action.
        boolean full = counts.size() >= MAX_KEYS && !counts.containsKey(key);
        String counted = full ? minute + "|" + action + "|everyone else" : key;
        if (counts.merge(counted, 1, Integer::sum) > perMinute) {
            synchronized (refusals) {
                refusals.merge(minute + action, new Refusals(minute * 60_000, action, 1),
                        (a, b) -> new Refusals(a.minute(), action, a.count() + 1));
            }
            throw new Rejection(RejectionCode.RATE_LIMITED);
        }
        return () -> counts.computeIfPresent(counted, (k, n) -> n - 1);
    }

    /** Call when the try was legitimate, so it does not count. */
    public interface Try {
        void succeeded();
    }

    /** Newest first. */
    public List<Refusals> recentRefusals() {
        synchronized (refusals) {
            return new ArrayList<>(refusals.values()).reversed();
        }
    }

    @Scheduled(fixedRate = 60_000)
    void forgetOldMinutes() {
        String current = clock.millis() / 60_000 + "|";
        counts.keySet().removeIf(key -> !key.startsWith(current));
    }

    /** X-Real-IP can be forged unless our own proxy is the only way in. */
    public String address(HttpServletRequest request) {
        String forwarded = settings.behindProxy() ? request.getHeader("X-Real-IP") : null;
        return network(forwarded == null ? request.getRemoteAddr() : forwarded);
    }

    /** One home or phone gets 2^64 IPv6 addresses to choose from. Their first half is what identifies it. */
    static String network(String address) {
        if (!address.contains(":")) return address;
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            return bytes.length == 4 ? InetAddress.getByAddress(bytes).getHostAddress() : HexFormat.of().formatHex(bytes, 0, 8);
        } catch (UnknownHostException e) {
            return address;
        }
    }
}
