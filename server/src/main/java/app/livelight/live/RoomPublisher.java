package app.livelight.live;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;

import com.fasterxml.jackson.annotation.JsonInclude;

import app.livelight.cluster.Bus;
import app.livelight.cluster.Outbox;
import app.livelight.cluster.Presence;
import app.livelight.crew.CohostStore;
import app.livelight.live.LiveAccess.Audience;
import app.livelight.live.Views.Snapshot;
import app.livelight.room.RoomEvents;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import app.livelight.shared.Metrics;
import app.livelight.shared.Settings;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends each connected screen the room's committed state. One of these runs on every
 * replica and knows only the sockets that replica holds. See docs/architecture.md.
 *
 * A room's screens can be spread over every replica, so a change committed on one has
 * three ways to reach the others, from fastest to surest:
 * 1. this replica's own screens are sent the new state right after the commit;
 * 2. the outbox note goes through Redis to every replica (Outbox, Bus);
 * 3. every replica regularly compares the versions of its rooms with the database
 *    (reconcile), which repairs any notice Redis lost, even the very last one.
 *
 * Every path ends the same way: read the room from PostgreSQL and send each screen its
 * own view. A screen is never sent the same version twice, so duplicates cost little.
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
    /** Per replica: this is about this process's memory and threads. */
    private static final int MAX_CONNECTIONS = 5_000;
    /** The rest is kept for players. Organisers are always let in. */
    private static final int MAX_BEFORE_PUBLIC_WAITS = 4_000;
    /** With Redis working, the database is still compared this often, for any notice lost on the way. */
    private static final long RECONCILE_EVERY_MS = 5_000;
    private static final long REVALIDATE_EVERY_MS = 30_000;

    /**
     * @param degraded true while this replica cannot hear Redis: it is still correct, but
     *                 changes made through other replicas may take a second to arrive
     * @param instance the replica's name, only when diagnostics are switched on for tests
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Event(int v, String kind, String type, UUID eventId, String room, long version, long serverTime, UUID causedBy, Object payload,
                 boolean degraded, String instance) {
    }

    record Heartbeat(int v, String kind, long serverTime) {
    }

    private static class Channel {
        final Set<ClientConnection> connections = ConcurrentHashMap.newKeySet();
        final AtomicBoolean queued = new AtomicBoolean();
        /** Held while reading and sending, so a client never gets an older state after a newer one. */
        final ReentrantLock sending = new ReentrantLock();
        /** The newest version this replica has read for the room. Notices at or below it are old news. */
        volatile long version = -1;
        /** Who was connected in the last state sent, so a change in presence that no notice reported is still noticed. */
        volatile String who;

        /** What this replica alone can see. Used when Redis cannot be asked. */
        Views.Presence local() {
            return new Views.Presence(connections.stream().anyMatch(c -> c.grant.audience().organiser()),
                    connections.stream().filter(c -> c.grant.audience() == Audience.PARTICIPANT)
                            .map(c -> c.grant.session().participantId()).collect(Collectors.toSet()));
        }
    }

    private final Map<UUID, Channel> channels = new ConcurrentHashMap<>();
    private final SnapshotLoader loader;
    private final SessionService sessions;
    private final JsonMapper json;
    private final Clock clock;
    private final Outbox outbox;
    private final Bus bus;
    private final Presence presence;
    private final JdbcClient jdbc;
    private final String instance;
    private final Counter repaired;
    private final Counter opened;
    private final Counter accessRetries;
    private final Timer loadTimer;
    private final Timer broadcastTimer;
    private final MeterRegistry meters;
    private volatile long lastReconcileMs;
    private volatile boolean wasDegraded;
    private volatile long lastRevalidateMs = System.currentTimeMillis();

    RoomPublisher(SnapshotLoader loader, SessionService sessions, JsonMapper json, Clock clock, Outbox outbox, Bus bus, Presence presence,
                  JdbcClient jdbc, Settings settings, MeterRegistry meters) {
        this.loader = loader;
        this.sessions = sessions;
        this.json = json;
        this.clock = clock;
        this.outbox = outbox;
        this.bus = bus;
        this.presence = presence;
        this.jdbc = jdbc;
        this.instance = settings.diagnostics() ? settings.instance() : null;
        this.repaired = Counter.builder("livelight.reconcile.repaired").description("Rooms found newer than their screens by reading the database").register(meters);
        this.opened = Counter.builder("livelight.websocket.opened").description("Live connections accepted, reconnections included").register(meters);
        this.accessRetries = Counter.builder("livelight.access.revalidation.retried")
                .description("Socket checks after an access change that failed and were retried").register(meters);
        this.loadTimer = Timer.builder("livelight.snapshot.load").description("Reading one consistent snapshot of a room from PostgreSQL")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.broadcastTimer = Timer.builder("livelight.broadcast")
                .description("Reading, checking sessions, building and queueing one room's views on this replica")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
        this.meters = meters;
        Gauge.builder("livelight.websocket.connections", this::openConnections).description("Live connections on this replica").register(meters);
        // Total and deepest send queue: a growing total with one deep queue is a slow client, not a slow server.
        Gauge.builder("livelight.websocket.queue.depth", () -> queued(false)).description("Messages waiting in every socket's send queue").register(meters);
        Gauge.builder("livelight.websocket.queue.max", () -> queued(true)).description("The deepest single socket send queue").register(meters);
        bus.listen(this::received);
        bus.onRecovered(this::catchUp);
        bus.countConnectionsWith(this::openConnections);
    }

    // ---- Changes ----

    /**
     * Call inside the transaction that changes the room. The outbox note commits with the
     * change; this replica's own screens are sent the new state right after the commit.
     * Nobody hears about a change that was rolled back.
     */
    public void publishAfterCommit(UUID roomId) {
        outbox.add(roomId, false);
        afterCommit(() -> publish(roomId));
    }

    /**
     * Call inside a transaction that may end someone's access: a sign-out, a recovered
     * host, a removed co-host. Every replica checks its sockets for the room against the
     * database, here at once and elsewhere when the note arrives.
     */
    public void accessChangedAfterCommit(UUID roomId) {
        outbox.add(roomId, true);
        afterCommit(() -> {
            // The change is already committed. Spring hands an exception thrown here to whoever
            // called commit, so a failed check of this replica's sockets used to make a committed
            // revocation look failed to the host (P4-004). It is retried instead. Nothing is
            // weakened meanwhile: the ACCESS note in the outbox reaches every replica, this one
            // included, and every broadcast checks the sessions again before sending a private view.
            try {
                Channel channel = channels.get(roomId);
                if (channel != null) revalidate(roomId, channel);
            } catch (RuntimeException e) {
                log.warn("Could not check the sockets of room {} after an access change; trying again: {}", roomId, e.toString());
                accessRetries.increment();
                revalidateLater(roomId, 1_000);
            }
            publish(roomId);
        });
    }

    private void revalidateLater(UUID roomId, long delayMs) {
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(delayMs);
                Channel channel = channels.get(roomId);
                if (channel != null) revalidate(roomId, channel);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                // The next notice, broadcast or 30-second revalidation tries again.
                log.warn("Could not check the sockets of room {} again: {}", roomId, e.toString());
            }
        });
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    /**
     * Sends the committed state to this replica's screens. Returns at once. Several quick
     * calls may become one snapshot, which is always the latest.
     */
    public void publish(UUID roomId) {
        Channel channel = channels.get(roomId);
        if (channel != null && channel.queued.compareAndSet(false, true)) Thread.startVirtualThread(() -> broadcast(roomId, channel));
    }

    private void received(Bus.Notice notice) {
        Channel channel = channels.get(notice.roomId());
        if (channel == null) return;
        switch (notice.kind()) {
            case "ROOM" -> {
                // Duplicates and notices that arrive late are expected; they change nothing.
                if (notice.version() < 0 || notice.version() > channel.version) publish(notice.roomId());
            }
            case "ACCESS" -> {
                revalidate(notice.roomId(), channel);
                publish(notice.roomId());
            }
            case "PRESENCE" -> {
                if (!notice.from().equals(bus.me())) publish(notice.roomId());
            }
            default -> {
            }
        }
    }

    // ---- Connections ----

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
        // Checked again now that revalidation can see this connection. Otherwise
        // one opened during a host recovery could slip through with a revoked session.
        if (connection.grant.session() != null && !sessions.stillValid(connection.grant.session())) {
            connection.revoke(UNAUTHORIZED);
            return;
        }
        opened.increment();
        presence.add(roomId, connection.id, connection.presenceKind(), participantOf(connection));
        // A public screen changes nothing anyone sees, so the other replicas are not bothered.
        if (connection.presenceKind().shown()) bus.trySend(new Bus.Notice("PRESENCE", roomId, -1, bus.me(), 0));
        publish(roomId);
    }

    /** A person is offline only when their last connection has gone. */
    void disconnect(ClientConnection connection) {
        UUID roomId = connection.grant.room().id();
        AtomicBoolean wasHere = new AtomicBoolean();
        channels.computeIfPresent(roomId, (id, channel) -> {
            wasHere.set(channel.connections.remove(connection));
            return channel.connections.isEmpty() ? null : channel;
        });
        // Refused as one too many: it was never counted, so there is nothing to undo.
        if (!wasHere.get()) return;
        presence.remove(roomId, connection.id);
        if (!connection.presenceKind().shown()) return;
        // A page reload reconnects within a moment; waiting avoids a flicker of "away".
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                return;
            }
            bus.trySend(new Bus.Notice("PRESENCE", roomId, -1, bus.me(), 0));
            publish(roomId);
        });
    }

    /** Approximate under simultaneous connects, which is enough to bound memory and work. */
    private boolean full(Channel channel, ClientConnection connection) {
        Session session = connection.grant.session();
        boolean organisers = connection.grant.organisers();
        if (!organisers && openConnections() >= (session == null ? MAX_BEFORE_PUBLIC_WAITS : MAX_CONNECTIONS)) return true;
        // Public screens are counted across every replica, so three replicas do not mean three times as many.
        if (session == null && !organisers) {
            Presence.Room everywhere = presence.read(connection.grant.room().id());
            if (everywhere != null && everywhere.publicScreens() >= MAX_PUBLIC_PER_ROOM) return true;
        }
        if (channel == null) return false;
        // The organisers' own big screens are counted apart, so an audience cannot push them out.
        long same = channel.connections.stream().filter(c -> session == null ? c.grant.session() == null && c.grant.organisers() == organisers
                : c.grant.session() != null && c.grant.session().tokenHash().equals(session.tokenHash())).count();
        return same >= (session == null ? MAX_PUBLIC_PER_ROOM : MAX_PER_SESSION);
    }

    private static UUID participantOf(ClientConnection c) {
        return c.grant.audience() == Audience.PARTICIPANT ? c.grant.session().participantId() : null;
    }

    /** Sockets on this replica only. The console adds up every replica's heartbeat for the whole. */
    public int openConnections() {
        return channels.values().stream().mapToInt(c -> c.connections.size()).sum();
    }

    private int queued(boolean deepest) {
        var depths = channels.values().stream().flatMap(c -> c.connections.stream()).mapToInt(ClientConnection::queued);
        return deepest ? depths.max().orElse(0) : depths.sum();
    }

    /** Players connected through any replica, or through this one if Redis cannot be asked. */
    public int connectedPlayers(UUID roomId) {
        return presenceOf(roomId, channels.get(roomId)).players().size();
    }

    /** Short, and different whenever the host's presence or the set of connected players changes. */
    private static String whoKey(Views.Presence who) {
        return who.hostHere() + ":" + who.players().size() + ":" + who.players().hashCode();
    }

    private Views.Presence presenceOf(UUID roomId, Channel channel) {
        Presence.Room everywhere = presence.read(roomId);
        if (everywhere != null) return new Views.Presence(everywhere.organiserHere(), everywhere.players());
        return channel == null ? new Views.Presence(false, Set.of()) : channel.local();
    }

    // ---- Access ----

    /**
     * Closes this replica's sockets in a room whose session the database no longer
     * accepts. One query per room, whatever the number of sockets.
     */
    private void revalidate(UUID roomId, Channel channel) {
        Map<String, List<ClientConnection>> byToken = channel.connections.stream().filter(c -> c.grant.session() != null)
                .collect(Collectors.groupingBy(c -> c.grant.session().tokenHash()));
        if (byToken.isEmpty()) return;
        Set<String> valid = sessions.stillValid(roomId, byToken.keySet());
        if (valid.size() < byToken.size() && gone(roomId, channel)) return;
        byToken.forEach((token, sockets) -> {
            if (!valid.contains(token)) sockets.forEach(c -> c.revoke(UNAUTHORIZED));
        });
    }

    /**
     * A deleted room's sessions went with it. Its screens are told the room is gone,
     * not that they were signed out.
     */
    private boolean gone(UUID roomId, Channel channel) {
        if (jdbc.sql("SELECT count(*) FROM rooms WHERE id = ?").param(roomId).query(Long.class).single() > 0) return false;
        channel.connections.forEach(c -> c.close(NO_SUCH_ROOM));
        return true;
    }

    // ---- Sending ----

    Object view(LiveAccess.Grant grant) {
        Audience a = grant.audience();
        Snapshot snapshot = loader.load(grant.room().id(), new SnapshotLoader.Needs(a.organiser(), a == Audience.PARTICIPANT));
        return view(snapshot, presenceOf(grant.room().id(), channels.get(grant.room().id())), grant);
    }

    private void broadcast(UUID roomId, Channel channel) {
        channel.sending.lock();
        long started = System.nanoTime();
        try {
            // Cleared before reading: a change committed from here on queues another broadcast.
            channel.queued.set(false);
            // Choose who to send to before reading, so everyone in the list is in the snapshot.
            // Someone who connects after this line queues a broadcast of their own.
            List<ClientConnection> recipients = List.copyOf(channel.connections);
            // Read only what these recipients are sent: a room with no organiser connected here
            // never reads the ledger lines, and one with no players never counts their presses.
            SnapshotLoader.Needs needs = new SnapshotLoader.Needs(recipients.stream().anyMatch(c -> c.grant.audience().organiser()),
                    recipients.stream().anyMatch(c -> c.grant.audience() == Audience.PARTICIPANT));
            Snapshot snapshot = loadTimer.record(() -> loader.load(roomId, needs));
            // Private views go only to sessions the database still accepts, even if the notice
            // that would have closed a socket was lost on the way.
            Set<String> tokens = recipients.stream().filter(c -> c.grant.session() != null).map(c -> c.grant.session().tokenHash()).collect(Collectors.toSet());
            Set<String> valid = tokens.isEmpty() ? Set.of() : sessions.stillValid(roomId, tokens);
            if (valid.size() < tokens.size() && gone(roomId, channel)) return;
            Views.Presence who = presenceOf(roomId, channel);
            String whoKey = whoKey(who);
            boolean degraded = !bus.healthy();
            // Screens that already show exactly this are skipped: notices often arrive twice.
            String shown = snapshot.room().version() + "|" + whoKey + "|" + degraded;
            String forPublic = null;
            for (ClientConnection c : recipients) {
                if (c.grant.session() != null && !valid.contains(c.grant.session().tokenHash())) {
                    c.revoke(UNAUTHORIZED);
                    continue;
                }
                if (shown.equals(c.shown)) continue;
                if (c.grant.audience() == Audience.COHOST) {
                    // Decided by this snapshot, so nothing is sent after access was taken away.
                    CohostStore.Cohost me = cohost(snapshot, c.grant);
                    if (me == null) {
                        c.revoke(UNAUTHORIZED);
                        continue;
                    }
                    // Permissions changed while the session stayed valid: states still waiting in this
                    // socket's queue were made for the old permissions, and may show scores that this
                    // co-host may no longer see. They are dropped before the new state is queued. Every
                    // snapshot is the whole state, so nothing is lost; only a message already being
                    // written to the network can still arrive.
                    String allowed = String.join(",", me.permissions());
                    if (c.permissions != null && !c.permissions.equals(allowed)) c.dropQueuedSnapshots();
                    c.permissions = allowed;
                    c.send(measured(Audience.COHOST, message(snapshot, Views.cohost(snapshot, who, me), degraded)));
                } else if (c.grant.session() != null) {
                    c.send(measured(c.grant.audience(), message(snapshot, view(snapshot, who, c.grant), degraded)));
                } else {
                    // One public message per broadcast, shared by every big screen and spectator.
                    if (forPublic == null) forPublic = measured(c.grant.audience(), message(snapshot, view(snapshot, who, c.grant), degraded));
                    c.send(forPublic);
                }
                c.shown = shown;
            }
            channel.version = Math.max(channel.version, snapshot.room().version());
            channel.who = whoKey;
        } catch (Rejection e) {
            // Deleted while a screen was left open.
            for (ClientConnection c : channel.connections) c.close(NO_SUCH_ROOM);
        } catch (RuntimeException e) {
            log.error("Could not publish room {}; trying again", roomId, e);
            publishLater(roomId, 1_000);
        } finally {
            channel.sending.unlock();
            broadcastTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    /** Records the size of one serialised view, by audience: the measure behind docs/performance.md. */
    private String measured(Audience audience, String message) {
        DistributionSummary.builder("livelight.snapshot.bytes").description("Size of one serialised room view")
                .baseUnit("bytes").tag("audience", audience.name().toLowerCase())
                .serviceLevelObjectives(Metrics.SIZE_BUCKETS).register(meters).record(message.length());
        return message;
    }

    private static CohostStore.Cohost cohost(Snapshot snapshot, LiveAccess.Grant grant) {
        return snapshot.cohosts().stream().filter(c -> c.accepted() && c.id().equals(grant.session().auditId())).findFirst().orElse(null);
    }

    private static Object view(Snapshot snapshot, Views.Presence presence, LiveAccess.Grant grant) {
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

    private String message(Snapshot s, Object view, boolean degraded) {
        RoomEvents.Event cause = s.cause();
        return json.writeValueAsString(new Event(1, "event", "room.snapshot", cause == null ? null : cause.id(), s.room().code(),
                s.room().version(), clock.millis(), cause == null ? null : cause.commandId(), view, degraded, instance));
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

    // ---- Repair ----

    /**
     * Compares this replica's rooms with the database in one query and refreshes any
     * that moved on. Every five seconds while Redis works, every second while it does
     * not. This is what repairs a lost notice, even when nothing else ever happens in
     * the room. Rooms that were deleted are found missing and their screens told.
     */
    @Scheduled(fixedDelay = 1_000)
    void reconcile() {
        long now = System.currentTimeMillis();
        boolean degraded = !bus.healthy();
        if (degraded != wasDegraded) {
            // Screens show whether live updates may lag, so they hear about the change either way.
            wasDegraded = degraded;
            channels.keySet().forEach(this::publish);
        }
        if (!degraded && now - lastReconcileMs < RECONCILE_EVERY_MS) return;
        lastReconcileMs = now;
        if (channels.isEmpty()) return;
        try {
            UUID[] ids = channels.keySet().toArray(UUID[]::new);
            Map<UUID, Long> versions = new HashMap<>();
            jdbc.sql("SELECT id, version FROM rooms WHERE id = ANY(?)").param(ids)
                    .query((rs, i) -> versions.put(rs.getObject("id", UUID.class), rs.getLong("version"))).list();
            for (UUID id : ids) {
                Channel channel = channels.get(id);
                Long version = versions.get(id);
                if (channel == null || (version != null && version <= channel.version)) continue;
                if (version != null && channel.version >= 0) repaired.increment();
                publish(id);
            }
            // Presence that changed with no notice: one was lost, or a dead replica's sockets have now run out.
            for (UUID id : ids) {
                Channel channel = channels.get(id);
                if (channel != null && channel.who != null && !whoKey(presenceOf(id, channel)).equals(channel.who)) publish(id);
            }
        } catch (RuntimeException e) {
            log.warn("Could not compare rooms with the database: {}", e.toString());
        }
        if (now - lastRevalidateMs >= REVALIDATE_EVERY_MS) {
            lastRevalidateMs = now;
            // Catches sessions that ran out on their own, and revocations whose notice was lost.
            channels.forEach((id, channel) -> {
                try {
                    revalidate(id, channel);
                } catch (RuntimeException e) {
                    log.warn("Could not check the sessions in room {}: {}", id, e.toString());
                }
            });
        }
    }

    /**
     * Redis works again: anything said meanwhile may be lost. Writes this replica's presence
     * back, and resends every room, because "degraded" on the screens must clear too.
     */
    private void catchUp() {
        refreshPresence();
        channels.keySet().forEach(this::publish);
        lastReconcileMs = 0;
    }

    /** Confirms that this replica's sockets are still open, and writes them again in case Redis lost them. */
    @Scheduled(fixedRate = 5_000)
    void refreshPresence() {
        Map<UUID, Map<String, Presence.Socket>> all = new HashMap<>();
        channels.forEach((roomId, channel) -> all.put(roomId, channel.connections.stream()
                .collect(Collectors.toMap(c -> c.id, c -> new Presence.Socket(c.presenceKind(), participantOf(c))))));
        if (!all.isEmpty()) presence.refresh(all);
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
