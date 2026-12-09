package app.livelight.cluster;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import app.livelight.shared.Settings;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Short notices between replicas over Redis Pub/Sub. See docs/adr/0023.
 *
 * Pub/Sub delivers to whoever is subscribed at that instant and forgets. A replica that
 * is briefly disconnected misses notices and is never told, so nothing here may be the
 * only way a change becomes visible: the outbox resends, and reconciliation reads the
 * database (RoomPublisher.reconcile).
 *
 * To know whether its own subscription really works, each replica sends itself a
 * heartbeat every two seconds. Hearing it back is the test. The same heartbeats tell
 * every replica which others are alive, which is how presence forgets a dead one.
 */
@Component
public class Bus {

    static final String CHANNEL = "livelight:notices";
    private static final Logger log = LoggerFactory.getLogger(Bus.class);
    private static final Duration HEALTHY_WITHIN = Duration.ofSeconds(6);
    /** A replica that has sent nothing for this long is treated as gone. */
    static final Duration PEER_TIMEOUT = Duration.ofSeconds(15);

    /**
     * Never carries data from a room, only which room changed and to which version.
     *
     * @param kind        ROOM: state changed. ACCESS: someone's access may have ended. PRESENCE: someone connected or left.
     *                    BEAT: a replica is alive
     * @param version     the room's version after the change; -1 when unknown, such as a deleted room
     * @param connections for BEAT, how many sockets the sender holds
     */
    public record Notice(String kind, UUID roomId, long version, String from, int connections) {

        public static Notice room(UUID roomId, long version, boolean access, String from) {
            return new Notice(access ? "ACCESS" : "ROOM", roomId, version, from, 0);
        }
    }

    /** What this replica last heard from another. */
    public record Peer(String id, int connections, long lastSeenMs) {
    }

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final String me;
    private final List<Consumer<Notice>> listeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> onRecovered = new CopyOnWriteArrayList<>();
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private volatile long ownBeatHeardMs;
    private volatile boolean healthy;
    private volatile IntSupplier localConnections = () -> 0;

    Bus(StringRedisTemplate redis, JsonMapper json, Settings settings, MeterRegistry meters) {
        this.redis = redis;
        this.json = json;
        this.me = settings.instance();
        Gauge.builder("livelight.redis.subscription.healthy", () -> healthy ? 1 : 0)
                .description("1 when this replica hears its own heartbeat through Redis").register(meters);
    }

    public String me() {
        return me;
    }

    public void listen(Consumer<Notice> listener) {
        listeners.add(listener);
    }

    /** Runs when the subscription works again after a gap, in which notices may have been missed. */
    public void onRecovered(Runnable action) {
        onRecovered.add(action);
    }

    public void countConnectionsWith(IntSupplier counter) {
        localConnections = counter;
    }

    /** Throws if Redis cannot be reached, so the caller can keep the notice and try again. */
    public void send(Notice notice) {
        redis.convertAndSend(CHANNEL, json.writeValueAsString(notice));
    }

    /** For advisory notices that are not worth retrying, such as presence. */
    public void trySend(Notice notice) {
        try {
            send(notice);
        } catch (RuntimeException e) {
            log.debug("Notice not sent: {}", e.toString());
        }
    }

    /** True while this replica's own heartbeats come back, which means it also hears everyone else. */
    public boolean healthy() {
        return healthy;
    }

    /** Replicas heard from recently, this one included. Presence ignores entries from any other. */
    public Set<String> alive() {
        long cutoff = System.currentTimeMillis() - PEER_TIMEOUT.toMillis();
        return Stream.concat(Stream.of(me), peers.values().stream().filter(p -> p.lastSeenMs() > cutoff).map(Peer::id))
                .collect(Collectors.toSet());
    }

    /** Every replica heard from recently, with its own count of sockets. Approximate by up to one heartbeat. */
    public List<Peer> replicas() {
        long cutoff = System.currentTimeMillis() - PEER_TIMEOUT.toMillis();
        return Stream.concat(Stream.of(new Peer(me, localConnections.getAsInt(), System.currentTimeMillis())),
                peers.values().stream().filter(p -> p.lastSeenMs() > cutoff)).sorted((a, b) -> a.id().compareTo(b.id())).toList();
    }

    void received(String message) {
        Notice notice;
        try {
            notice = json.readValue(message, Notice.class);
        } catch (RuntimeException e) {
            log.warn("Ignored an unreadable notice");
            return;
        }
        if (notice.kind().equals("BEAT")) {
            if (notice.from().equals(me)) {
                ownBeatHeardMs = System.currentTimeMillis();
                if (!healthy) changeHealth(true);
            } else peers.put(notice.from(), new Peer(notice.from(), notice.connections(), System.currentTimeMillis()));
            return;
        }
        for (Consumer<Notice> listener : listeners) {
            try {
                listener.accept(notice);
            } catch (RuntimeException e) {
                log.error("A notice for room {} could not be handled", notice.roomId(), e);
            }
        }
    }

    @Scheduled(initialDelay = 0, fixedRate = 2_000)
    void heartbeat() {
        trySend(new Notice("BEAT", null, 0, me, localConnections.getAsInt()));
        if (healthy && System.currentTimeMillis() - ownBeatHeardMs > HEALTHY_WITHIN.toMillis()) changeHealth(false);
    }

    private synchronized void changeHealth(boolean now) {
        if (now == healthy) return;
        healthy = now;
        if (now) {
            log.info("Redis notices are flowing; checking every room for anything missed");
            // Off the listener thread: catching up reads the database.
            Thread.startVirtualThread(() -> onRecovered.forEach(Runnable::run));
        } else {
            log.warn("Not hearing this replica's own heartbeat through Redis; live updates fall back to reading the database");
        }
    }

    @Configuration
    static class Subscription {

        /**
         * While Redis is unreachable, fail at once instead of queueing commands until a
         * timeout. Every caller has a fallback, and waiting would only slow requests down.
         */
        @Bean
        org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer failFast() {
            return builder -> builder.clientOptions(io.lettuce.core.ClientOptions.builder()
                    .disconnectedBehavior(io.lettuce.core.ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build());
        }

        /** Spring's container re-subscribes by itself after Redis comes back. */
        @Bean
        RedisMessageListenerContainer notices(RedisConnectionFactory redis, Bus bus) {
            var container = new RedisMessageListenerContainer();
            container.setConnectionFactory(redis);
            container.setRecoveryBackoff(new org.springframework.util.backoff.FixedBackOff(1_000, Long.MAX_VALUE));
            container.addMessageListener((message, pattern) -> bus.received(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8)),
                    new ChannelTopic(CHANNEL));
            // Started below instead: the first subscription must not stop the server from starting.
            container.setAutoStartup(false);
            return container;
        }

        /**
         * A replica must start, and serve, even when Redis is down: PostgreSQL holds
         * everything that matters. Until the first subscription succeeds this keeps
         * trying in the background; after that the container recovers by itself.
         */
        @Bean
        org.springframework.context.SmartLifecycle subscribeWhenRedisIsThere(RedisMessageListenerContainer notices) {
            return new org.springframework.context.SmartLifecycle() {
                private volatile Thread trying;

                @Override
                public void start() {
                    trying = Thread.ofVirtual().name("redis-subscribe").start(() -> {
                        while (!Thread.currentThread().isInterrupted()) {
                            try {
                                notices.start();
                                return;
                            } catch (RuntimeException e) {
                                log.warn("Cannot subscribe to Redis yet ({}); serving without live notices from other replicas", e.toString());
                                try {
                                    Thread.sleep(2_000);
                                } catch (InterruptedException stop) {
                                    return;
                                }
                            }
                        }
                    });
                }

                @Override
                public void stop() {
                    Thread t = trying;
                    trying = null;
                    if (t != null) t.interrupt();
                    notices.stop();
                }

                @Override
                public boolean isRunning() {
                    return trying != null;
                }
            };
        }
    }
}
