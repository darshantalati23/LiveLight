package app.livelight.cluster;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Who is connected to a room, whichever replica holds their socket. See docs/adr/0025.
 *
 * Each room is one Redis hash. Every open socket is one field, named by its replica and
 * a socket id, so closing one tab leaves the person's other tab counted. A replica that
 * dies cannot remove its fields; they are ignored as soon as its heartbeats stop
 * (Bus.PEER_TIMEOUT) and cleaned away by whoever reads them next. Each hash also expires
 * a minute after its last refresh, so nothing piles up.
 *
 * Presence only decides what screens show ("connected", "host away"). It never decides
 * who may buzz or judge: that is always the session in PostgreSQL.
 */
@Component
public class Presence {

    private static final Logger log = LoggerFactory.getLogger(Presence.class);
    static final Duration ROOM_TTL = Duration.ofSeconds(60);

    /** What one socket is. Never a token: Redis holds no credentials. */
    public enum Kind { HOST, COHOST, PLAYER, ORGANISER_SCREEN, PUBLIC }

    /** @param players the participants with at least one socket. Public screens are counted, not named */
    public record Room(boolean organiserHere, Set<UUID> players, int publicScreens) {
    }

    private final StringRedisTemplate redis;
    private final Bus bus;

    Presence(StringRedisTemplate redis, Bus bus) {
        this.redis = redis;
        this.bus = bus;
    }

    private static String key(UUID roomId) {
        return "livelight:presence:" + roomId;
    }

    /** @param participantId set for a player only */
    public void add(UUID roomId, String socketId, Kind kind, UUID participantId) {
        try {
            redis.opsForHash().put(key(roomId), bus.me() + "/" + socketId, kind == Kind.PLAYER ? "PLAYER:" + participantId : kind.name());
            redis.expire(key(roomId), ROOM_TTL);
        } catch (RuntimeException e) {
            log.debug("Presence not recorded: {}", e.toString());
        }
    }

    public void remove(UUID roomId, String socketId) {
        try {
            redis.opsForHash().delete(key(roomId), bus.me() + "/" + socketId);
        } catch (RuntimeException e) {
            log.debug("Presence not removed: {}", e.toString());
        }
    }

    /**
     * Writes every socket this replica holds again, and pushes the expiry back. Called
     * regularly, and at once after Redis returns, when anything written meanwhile was lost.
     */
    public void refresh(Map<UUID, Map<String, String>> socketsByRoom) {
        try {
            redis.executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
                socketsByRoom.forEach((roomId, sockets) -> {
                    byte[] key = key(roomId).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    Map<byte[], byte[]> fields = new HashMap<>();
                    sockets.forEach((socketId, value) -> fields.put((bus.me() + "/" + socketId).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                    if (!fields.isEmpty()) connection.hashCommands().hMSet(key, fields);
                    connection.keyCommands().expire(key, ROOM_TTL.toSeconds());
                });
                return null;
            });
        } catch (RuntimeException e) {
            log.debug("Presence not refreshed: {}", e.toString());
        }
    }

    /** The value stored for a socket, as refresh() needs it. */
    public static String value(Kind kind, UUID participantId) {
        return kind == Kind.PLAYER ? "PLAYER:" + participantId : kind.name();
    }

    /**
     * Everyone connected to a room through any live replica, or null if Redis cannot
     * be asked. The caller then knows only its own sockets and must say so.
     */
    public Room read(UUID roomId) {
        // Without its own heartbeat this replica cannot tell a dead replica from a live one it cannot hear.
        if (!bus.healthy()) return null;
        Map<Object, Object> fields;
        try {
            fields = redis.opsForHash().entries(key(roomId));
        } catch (RuntimeException e) {
            return null;
        }
        Set<String> alive = bus.alive();
        boolean organiser = false;
        Set<UUID> players = new HashSet<>();
        int publicScreens = 0;
        List<Object> dead = new java.util.ArrayList<>();
        for (var field : fields.entrySet()) {
            String name = (String) field.getKey();
            if (!alive.contains(name.substring(0, name.lastIndexOf('/')))) {
                dead.add(name);
                continue;
            }
            String value = (String) field.getValue();
            if (value.startsWith("PLAYER:")) players.add(UUID.fromString(value.substring(7)));
            else if (value.equals("PUBLIC")) publicScreens++;
            else if (!value.equals("ORGANISER_SCREEN")) organiser = true;
        }
        if (!dead.isEmpty()) {
            try {
                redis.opsForHash().delete(key(roomId), dead.toArray());
            } catch (RuntimeException e) {
                // Tried again by the next reader.
            }
        }
        return new Room(organiser, players, publicScreens);
    }
}
