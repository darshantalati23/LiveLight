package app.livelight.live;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;

import app.livelight.live.LiveAccess.Audience;
import app.livelight.live.Views.Presence;
import app.livelight.live.Views.Snapshot;
import app.livelight.crew.CohostStore;
import app.livelight.room.RoomEvents;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Knows who is connected to each room and sends them its state after a commit.
 * Single-instance: connections and presence live in this process's memory.
 */
@Component
public class RoomPublisher {

    static final CloseStatus UNAUTHORIZED = new CloseStatus(4401, "No valid session");
    static final CloseStatus NO_SUCH_ROOM = new CloseStatus(4404, "No such room");
    private static final Logger log = LoggerFactory.getLogger(RoomPublisher.class);
    private static final long SILENCE_LIMIT_MS = 35_000;
    // Each kind has its own allowance, so spectators can never keep players or the host out.
    private static final int MAX_PER_SESSION = 10;
    private static final int MAX_PUBLIC_PER_ROOM = 300;
    private static final int MAX_CONNECTIONS = 5_000;
    /** The rest is kept for players. Organisers are always let in. */
    private static final int MAX_BEFORE_PUBLIC_WAITS = 4_000;

    record Event(int v, String kind, String type, UUID eventId, String room, long version, long serverTime, UUID causedBy, Object payload) {
    }

    record Heartbeat(int v, String kind, long serverTime) {
    }

    private static class Channel {
        final Set<ClientConnection> connections = ConcurrentHashMap.newKeySet();
        final AtomicBoolean queued = new AtomicBoolean();
        /** Held while reading and sending, so a client never gets an older state after a newer one. */
        final ReentrantLock sending = new ReentrantLock();

        Presence presence() {
            return new Presence(connections.stream().anyMatch(c -> c.grant.audience().organiser()),
                    connections.stream().filter(c -> c.grant.audience() == Audience.PARTICIPANT)
                            .map(c -> c.grant.session().participantId()).collect(Collectors.toSet()));
        }
    }

    private final Map<UUID, Channel> channels = new ConcurrentHashMap<>();
    private final SnapshotLoader loader;
    private final SessionService sessions;
    private final JsonMapper json;
    private final Clock clock;

    RoomPublisher(SnapshotLoader loader, SessionService sessions, JsonMapper json, Clock clock) {
        this.loader = loader;
        this.sessions = sessions;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Sends the committed state to everyone in the room. Returns at once. Several quick
     * calls may become one snapshot, which is always the latest.
     */
    public void publish(UUID roomId) {
        Channel channel = channels.get(roomId);
        if (channel != null && channel.queued.compareAndSet(false, true)) Thread.startVirtualThread(() -> broadcast(roomId, channel));
    }

    /** Call inside the transaction. Nobody is told about a change that was rolled back. */
    public void publishAfterCommit(UUID roomId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publish(roomId);
            }
        });
    }

    void connect(ClientConnection connection) {
        UUID roomId = connection.grant.room().id();
        if (full(channels.get(roomId), connection)) {
            connection.close(ClientConnection.TOO_MANY);
            return;
        }
        Channel channel = channels.compute(roomId, (id, existing) -> {
            Channel c = existing == null ? new Channel() : existing;
            c.connections.add(connection);
            return c;
        });
        // Checked again now that disconnectRevoked can see this connection. Otherwise
        // one opened during a host recovery could slip through with a revoked session.
        if (connection.grant.session() != null && !sessions.stillValid(connection.grant.session())) {
            connection.close(UNAUTHORIZED);
            return;
        }
        publish(roomId);
    }

    /** A person is offline only when their last connection has gone. */
    void disconnect(ClientConnection connection) {
        UUID roomId = connection.grant.room().id();
        channels.computeIfPresent(roomId, (id, channel) -> {
            channel.connections.remove(connection);
            return channel.connections.isEmpty() ? null : channel;
        });
        // A page reload reconnects within a moment; waiting avoids a flicker of "away".
        publishLater(roomId, 2_000);
    }

    /** Approximate under simultaneous connects, which is enough to bound memory and work. */
    private boolean full(Channel channel, ClientConnection connection) {
        Session session = connection.grant.session();
        boolean organisers = connection.grant.organisers();
        if (!organisers && openConnections() >= (session == null ? MAX_BEFORE_PUBLIC_WAITS : MAX_CONNECTIONS)) return true;
        if (channel == null) return false;
        // The organisers' own big screens are counted apart, so an audience cannot push them out.
        long same = channel.connections.stream().filter(c -> session == null ? c.grant.session() == null && c.grant.organisers() == organisers
                : c.grant.session() != null && c.grant.session().tokenHash().equals(session.tokenHash())).count();
        return same >= (session == null ? MAX_PUBLIC_PER_ROOM : MAX_PER_SESSION);
    }

    public int openConnections() {
        return channels.values().stream().mapToInt(c -> c.connections.size()).sum();
    }

    public int connectedPlayers(UUID roomId) {
        Channel channel = channels.get(roomId);
        return channel == null ? 0 : channel.presence().players().size();
    }

    /** Closes the sockets of organisers whose session has ended. */
    public void disconnectRevoked(UUID roomId) {
        Channel channel = channels.get(roomId);
        if (channel == null) return;
        for (ClientConnection c : channel.connections)
            if (c.grant.audience().organiser() && !sessions.stillValid(c.grant.session())) c.close(UNAUTHORIZED);
    }

    /** Catches sessions that ran out on their own while a desk was left open. */
    @Scheduled(fixedDelay = 60_000)
    void disconnectExpired() {
        channels.keySet().forEach(this::disconnectRevoked);
    }

    Object view(LiveAccess.Grant grant) {
        Channel channel = channels.getOrDefault(grant.room().id(), new Channel());
        return view(loader.load(grant.room().id()), channel.presence(), grant);
    }

    private void broadcast(UUID roomId, Channel channel) {
        channel.sending.lock();
        try {
            // Cleared before reading: a change committed from here on queues another broadcast.
            channel.queued.set(false);
            // Choose who to send to before reading, so everyone in the list is in the snapshot.
            // Someone who connects after this line queues a broadcast of their own.
            List<ClientConnection> recipients = List.copyOf(channel.connections);
            Snapshot snapshot = loader.load(roomId);
            Presence presence = channel.presence();
            String forPublic = null;
            for (ClientConnection c : recipients) {
                if (c.grant.audience() == Audience.COHOST) {
                    // Decided by this snapshot, so nothing is sent after access was taken away.
                    CohostStore.Cohost me = cohost(snapshot, c.grant);
                    if (me == null) c.close(UNAUTHORIZED);
                    else c.send(message(snapshot, Views.cohost(snapshot, presence, me)));
                } else if (c.grant.session() != null) {
                    c.send(message(snapshot, view(snapshot, presence, c.grant)));
                } else {
                    if (forPublic == null) forPublic = message(snapshot, view(snapshot, presence, c.grant));
                    c.send(forPublic);
                }
            }
        } catch (Rejection e) {
            // Deleted by retention while a screen was left open.
            for (ClientConnection c : channel.connections) c.close(NO_SUCH_ROOM);
        } catch (RuntimeException e) {
            log.error("Could not publish room {}; trying again", roomId, e);
            publishLater(roomId, 1_000);
        } finally {
            channel.sending.unlock();
        }
    }

    private static CohostStore.Cohost cohost(Snapshot snapshot, LiveAccess.Grant grant) {
        return snapshot.cohosts().stream().filter(c -> c.accepted() && c.id().equals(grant.session().auditId())).findFirst().orElse(null);
    }

    private static Object view(Snapshot snapshot, Presence presence, LiveAccess.Grant grant) {
        return switch (grant.audience()) {
            case HOST -> Views.host(snapshot, presence);
            case COHOST -> {
                CohostStore.Cohost me = cohost(snapshot, grant);
                if (me == null) throw new Rejection(RejectionCode.UNAUTHORIZED);
                yield Views.cohost(snapshot, presence, me);
            }
            case PARTICIPANT -> Views.participant(snapshot, presence, grant.session().participantId());
            case DISPLAY, SPECTATOR -> Views.forPublic(snapshot, presence);
        };
    }

    private String message(Snapshot s, Object view) {
        RoomEvents.Event cause = s.events().isEmpty() ? null : s.events().getLast();
        return json.writeValueAsString(new Event(1, "event", "room.snapshot", cause == null ? null : cause.id(), s.room().code(),
                s.room().version(), clock.millis(), cause == null ? null : cause.commandId(), view));
    }

    private void publishLater(UUID roomId, long delayMs) {
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(delayMs);
                publish(roomId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Finds connections that died without closing, such as a phone that left the Wi-Fi. */
    @Scheduled(fixedRate = 10_000)
    void heartbeat() {
        String beat = json.writeValueAsString(new Heartbeat(1, "heartbeat", clock.millis()));
        for (Channel channel : channels.values()) {
            for (ClientConnection c : channel.connections) {
                if (c.silentFor(SILENCE_LIMIT_MS)) {
                    c.close(ClientConnection.TOO_SLOW);
                } else {
                    c.send(beat);
                    c.ping();
                }
            }
        }
    }
}
