package app.livelight.live;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import app.livelight.cluster.Presence;
import io.micrometer.core.instrument.Timer;

/**
 * One open socket. Messages go into an outbox that a dedicated virtual thread
 * writes out, so a phone on bad Wi-Fi can only ever hold up itself.
 */
class ClientConnection {

    static final CloseStatus TOO_SLOW = new CloseStatus(4408, "Too slow or silent");
    /** The client waits and tries again. */
    static final CloseStatus TOO_MANY = new CloseStatus(4429, "Too many connections");
    private static final int OUTBOX_SIZE = 64;
    /** Present in every serialised room state (RoomPublisher.Event) and in no acknowledgement or heartbeat. */
    static final String SNAPSHOT_MARK = "\"type\":\"room.snapshot\"";
    private static final int COMMANDS_PER_WINDOW = 40;
    private static final long WINDOW_MS = 10_000;

    final LiveAccess.Grant grant;
    /** Names this socket in presence. Random and short: it identifies nothing outside this process. */
    final String id = UUID.randomUUID().toString().substring(0, 13);
    /** What this socket was last sent, so a notice that arrives twice is not sent twice. Written only by the room's sender. */
    volatile String shown;
    /** For a co-host, the permissions the queued states were made for. Written only by the room's sender. */
    volatile String permissions;
    private final WebSocketSession socket;
    private final BlockingQueue<WebSocketMessage<?>> outbox = new ArrayBlockingQueue<>(OUTBOX_SIZE);
    private final Thread writer;
    /** How long each write to the network takes; null in unit tests. */
    private final Timer writes;
    private volatile long lastHeard = System.currentTimeMillis();
    /** Set when access ends. From then on nothing is queued or written, whoever tries. */
    private volatile boolean revoked;
    private long windowStart;
    private int commandsInWindow;

    ClientConnection(WebSocketSession socket, LiveAccess.Grant grant) {
        this(socket, grant, null);
    }

    ClientConnection(WebSocketSession socket, LiveAccess.Grant grant, Timer writes) {
        this.socket = socket;
        this.grant = grant;
        this.writes = writes;
        this.writer = Thread.ofVirtual().name("outbox-" + socket.getId()).start(this::writeOutbox);
    }

    /** Messages waiting to be written: a measure of how far behind this client is. */
    int queued() {
        return outbox.size();
    }

    /**
     * Throws away room states still waiting to be written. Acknowledgements and heartbeats
     * stay: a client waits for its acks. Safe because each state is complete, so the next
     * one queued replaces everything dropped.
     */
    void dropQueuedSnapshots() {
        outbox.removeIf(m -> m instanceof TextMessage t && t.getPayload().contains(SNAPSHOT_MARK));
    }

    /** Never blocks. A client that cannot keep up is dropped; it recovers by reconnecting. */
    void send(String json) {
        if (revoked) return;
        if (!outbox.offer(new TextMessage(json))) close(TOO_SLOW);
    }

    void ping() {
        if (!revoked) outbox.offer(new PingMessage());
    }

    void heard() {
        lastHeard = System.currentTimeMillis();
    }

    boolean silentFor(long ms) {
        return System.currentTimeMillis() - lastHeard > ms;
    }

    /** Only called from this socket's own reading thread, so it needs no locking. */
    boolean overCommandLimit() {
        long now = System.currentTimeMillis();
        if (now - windowStart > WINDOW_MS) {
            windowStart = now;
            commandsInWindow = 0;
        }
        return ++commandsInWindow > COMMANDS_PER_WINDOW;
    }

    /**
     * Access has ended. Messages still waiting in the outbox are thrown away before the
     * close, and a broadcast already under way cannot add more, so nothing private is sent
     * afterwards. One already being written cannot be recalled: that is the only state
     * that can still arrive after a revocation.
     */
    void revoke(CloseStatus status) {
        revoked = true;
        outbox.clear();
        close(status);
    }

    Presence.Kind presenceKind() {
        return switch (grant.audience()) {
            case HOST -> Presence.Kind.HOST;
            case COHOST -> Presence.Kind.COHOST;
            case PARTICIPANT -> Presence.Kind.PLAYER;
            case DISPLAY, SPECTATOR -> grant.organisers() ? Presence.Kind.ORGANISER_SCREEN : Presence.Kind.PUBLIC;
        };
    }

    /** Closing can wait on a stuck write, so it happens on a thread of its own. */
    void close(CloseStatus status) {
        Thread.startVirtualThread(() -> {
            try {
                socket.close(status);
            } catch (IOException | RuntimeException e) {
                // Already gone.
            }
        });
    }

    void stopped() {
        writer.interrupt();
    }

    private void writeOutbox() {
        try {
            while (true) {
                WebSocketMessage<?> next = outbox.take();
                if (revoked) continue;
                long started = System.nanoTime();
                socket.sendMessage(next);
                if (writes != null) writes.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            // The socket closed.
        } catch (IOException | RuntimeException e) {
            close(CloseStatus.SESSION_NOT_RELIABLE);
        }
    }
}
