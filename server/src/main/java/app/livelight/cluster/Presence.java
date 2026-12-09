package app.livelight.cluster;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Who is connected to a room, whichever replica holds their socket. See docs/adr/0026.
 *
 * Each room is one Redis hash. Every open socket is one field, named by its replica and
 * a socket id, so closing one tab leaves the person's other tab counted. Each field's
 * value says what the socket is and when its replica last confirmed it. Replicas
 * confirm all their sockets every five seconds (RoomPublisher.refreshPresence).
 *
 * A replica that dies cannot remove its fields, so a field not confirmed for LEASE is
 * ignored, and one older than FORGET_AFTER is removed by whoever reads it. This needs no
 * knowledge of which replicas are alive, so a replica that has just started, or just
 * heard Redis again, cannot mistake a live replica's sockets for a dead one's.
 *
 * Times are the database's (DatabaseClock), which every replica reads the same way.
 *
 * Presence only decides what screens show ("connected", "host away"). It never decides
 * who may buzz or judge: that is always the session in PostgreSQL.
 */
@Component
public class Presence {

    private static final Logger log = LoggerFactory.getLogger(Presence.class);
    /** How often each replica confirms its sockets. */
    public static final Duration REFRESH_EVERY = Duration.ofSeconds(5);
    /** Three missed confirmations: the replica is gone, or cannot reach Redis. */
    static final Duration LEASE = Duration.ofSeconds(15);
    static final Duration FORGET_AFTER = Duration.ofSeconds(60);

    /** What one socket is. Never a token: Redis holds no credentials. */
    public enum Kind {
        HOST, COHOST, PLAYER, ORGANISER_SCREEN, PUBLIC;

        /** Whether this kind changes what screens show. A public screen coming or going does not. */
        public boolean shown() {
            return this == HOST || this == COHOST || this == PLAYER;
        }
    }

    /** @param players the participants with at least one socket. Public screens are counted, not named */
    public record Room(boolean organiserHere, Set<UUID> players, int publicScreens) {
    }

    /** One of this replica's sockets, as refresh() needs it. */
    public record Socket(Kind kind, UUID participantId) {
    }

    private final StringRedisTemplate redis;
    private final Bus bus;
    private final DatabaseClock clock;

    Presence(StringRedisTemplate redis, Bus bus, DatabaseClock clock) {
        this.redis = redis;
        this.bus = bus;
        this.clock = clock;
    }

    private static String key(UUID roomId) {
        return "livelight:presence:" + roomId;
    }

    /**
     * The value stored for one socket: "PLAYER:<participant id>@<time>" or, for
     * anyone else, "HOST@<time>" and so on.
     */
    static String entry(Kind kind, UUID participantId, long confirmedAtMs) {
        return (kind == Kind.PLAYER ? "PLAYER:" + participantId : kind.name()) + "@" + confirmedAtMs;
    }

    /** @param participantId set for a player only */
    public void add(UUID roomId, String socketId, Kind kind, UUID participantId) {
        Map<String, Socket> socket = new HashMap<>();
        socket.put(socketId, new Socket(kind, participantId));
        refresh(Map.of(roomId, socket));
    }

    public void remove(UUID roomId, String socketId) {
        if (!bus.redisUsable()) return;
        try {
            redis.opsForHash().delete(key(roomId), bus.me() + "/" + socketId);
        } catch (RuntimeException e) {
            bus.redisFailed();
            // Left behind, the field is ignored once its lease runs out.
            log.debug("Presence not removed: {}", e.toString());
        }
    }

    /**
     * Confirms every given socket now, and pushes back each room's expiry. Called for all
     * of this replica's sockets every REFRESH_EVERY, and at once after Redis returns.
     */
    public void refresh(Map<UUID, Map<String, Socket>> socketsByRoom) {
        if (!bus.redisUsable()) return;
        long now = clock.millis();
        try {
            redis.executePipelined((RedisCallback<Object>) connection -> {
                socketsByRoom.forEach((roomId, sockets) -> {
                    byte[] key = bytes(key(roomId));
                    Map<byte[], byte[]> fields = new HashMap<>();
                    sockets.forEach((socketId, s) -> fields.put(bytes(bus.me() + "/" + socketId), bytes(entry(s.kind(), s.participantId(), now))));
                    if (!fields.isEmpty()) connection.hashCommands().hMSet(key, fields);
                    connection.keyCommands().expire(key, FORGET_AFTER.toSeconds());
                });
                return null;
            });
        } catch (RuntimeException e) {
            bus.redisFailed();
            log.debug("Presence not refreshed: {}", e.toString());
        }
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Everyone connected to a room through any replica, or null if Redis cannot be asked.
     * The caller then knows only its own sockets and must say so.
     */
    public Room read(UUID roomId) {
        if (!bus.redisUsable()) return null;
        Map<Object, Object> fields;
        try {
            fields = redis.opsForHash().entries(key(roomId));
        } catch (RuntimeException e) {
            bus.redisFailed();
            return null;
        }
        long now = clock.millis();
        boolean organiser = false;
        Set<UUID> players = new HashSet<>();
        int publicScreens = 0;
        List<Object> forgotten = new ArrayList<>();
        for (var field : fields.entrySet()) {
            String value = String.valueOf(field.getValue());
            int at = value.lastIndexOf('@');
            if (at < 0) {
                forgotten.add(field.getKey()); // Not written by this version.
                continue;
            }
            long confirmed;
            try {
                confirmed = Long.parseLong(value.substring(at + 1));
            } catch (NumberFormatException e) {
                confirmed = 0; // Not written by this version: forgotten below.
            }
            long age = now - confirmed;
            if (age > FORGET_AFTER.toMillis()) {
                forgotten.add(field.getKey());
                continue;
            }
            if (age > LEASE.toMillis()) continue;
            String what = value.substring(0, at);
            if (what.startsWith("PLAYER:")) {
                try {
                    players.add(UUID.fromString(what.substring(7)));
                } catch (IllegalArgumentException e) {
                    // Not a participant id; ignored.
                }
            } else if (what.equals("PUBLIC")) publicScreens++;
            else if (!what.equals("ORGANISER_SCREEN")) organiser = true;
        }
        if (!forgotten.isEmpty()) {
            try {
                redis.opsForHash().delete(key(roomId), forgotten.toArray());
            } catch (RuntimeException e) {
                // Tried again by the next reader.
            }
        }
        return new Room(organiser, players, publicScreens);
    }
}
