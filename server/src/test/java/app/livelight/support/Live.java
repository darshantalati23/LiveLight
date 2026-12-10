package app.livelight.support;

import java.net.URI;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import tools.jackson.databind.JsonNode;

/** One live connection. Waits for conditions, never for a fixed time. */
public class Live implements WebSocket.Listener {

    public record Ack(boolean accepted, String code, boolean duplicate, long roomVersion) {
    }

    private final String room;
    private final WebSocket socket;
    private final StringBuilder partial = new StringBuilder();
    private final List<String> raw = new CopyOnWriteArrayList<>();
    private final Map<String, CompletableFuture<Ack>> acks = new ConcurrentHashMap<>();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private JsonNode snapshot;
    private JsonNode lastEvent;
    private long snapshotVersion;
    private String problem;

    Live(String room, WebSocket.Builder builder, URI uri, String origin, String cookies) {
        this.room = room;
        if (origin != null) builder.header("Origin", origin);
        if (!cookies.isEmpty()) builder.header("Cookie", cookies);
        // Bounded, so a server that never answers fails the test instead of hanging it.
        this.socket = builder.connectTimeout(java.time.Duration.ofSeconds(10)).buildAsync(uri, this).orTimeout(30, TimeUnit.SECONDS).join();
    }

    // ---- Sending ----

    public Ack send(String type) {
        return send(type, null, Map.of());
    }

    public Ack send(String type, String attemptId, Map<String, ?> payload) {
        return send(UUID.randomUUID(), type, attemptId, payload);
    }

    public Ack send(UUID id, String type, String attemptId, Map<String, ?> payload) {
        return wait(sendAsync(id, type, attemptId, payload));
    }

    public CompletableFuture<Ack> sendAsync(UUID id, String type, String attemptId, Map<String, ?> payload) {
        CompletableFuture<Ack> ack = new CompletableFuture<>();
        acks.put(id.toString(), ack);
        var message = Browser.JSON.createObjectNode().put("v", 1).put("id", id.toString()).put("type", type).put("room", room)
                .put("attemptId", attemptId);
        message.set("payload", Browser.JSON.valueToTree(payload));
        sendText(message.toString());
        return ack;
    }

    public void sendText(String text) {
        socket.sendText(text, true).orTimeout(10, TimeUnit.SECONDS).join();
    }

    public void drop() {
        socket.abort();
    }

    // ---- Receiving ----

    /** The newest snapshot payload, once it satisfies the condition. */
    public synchronized JsonNode until(Predicate<JsonNode> condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (snapshot == null || !condition.test(snapshot)) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0) throw new AssertionError("Condition never became true. Last snapshot: " + snapshot);
            try {
                wait(left);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return snapshot;
    }

    /** Like until(), with a longer wait for what crosses replicas, restarts or outages. */
    public synchronized JsonNode within(int seconds, Predicate<JsonNode> condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (snapshot == null || !condition.test(snapshot)) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0) throw new AssertionError("Not true within " + seconds + " s. Last snapshot: " + snapshot);
            try {
                wait(left);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return snapshot;
    }

    /** The whole last event, envelope included. */
    public synchronized JsonNode lastEvent() {
        return lastEvent;
    }

    /** The size in bytes (UTF-8) of the newest room snapshot exactly as it arrived, envelope included. */
    public int lastSnapshotBytes() {
        for (int i = raw.size() - 1; i >= 0; i--)
            if (raw.get(i).contains("\"type\":\"room.snapshot\"")) return raw.get(i).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        throw new AssertionError("No snapshot yet");
    }

    /** How many snapshots arrived carrying this room version. Duplicates from Redis must not show here. */
    public long eventsAt(long version) {
        return raw.stream().map(Browser.JSON::readTree)
                .filter(m -> m.path("kind").asString("").equals("event") && m.path("version").longValue() == version).count();
    }

    public long version() {
        return snapshotVersion;
    }

    public int closeCodeWithin(int seconds) {
        return closed.orTimeout(seconds, TimeUnit.SECONDS).join();
    }

    public boolean isClosed() {
        return closed.isDone();
    }

    public JsonNode first() {
        return until(s -> true);
    }

    public JsonNode untilPhase(String phase) {
        return until(s -> s.at("/game/phase").asString("").equals(phase));
    }

    public JsonNode untilVersion(long version) {
        return until(s -> snapshotVersion >= version);
    }

    public String attemptId() {
        return first().at("/game/round/id").asString(null);
    }

    /** Every byte of text this connection was ever sent. */
    public String everythingReceived() {
        return String.join("\n", raw);
    }

    public synchronized String problem() throws InterruptedException {
        if (problem == null) wait(10_000);
        return problem;
    }

    public int closeCode() {
        return wait(closed);
    }

    @Override
    public synchronized CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            String text = partial.toString();
            partial.setLength(0);
            raw.add(text);
            JsonNode message = Browser.JSON.readTree(text);
            switch (message.path("kind").asString("")) {
                case "ack" -> acks.get(message.path("commandId").asString("")).complete(new Ack(
                        message.path("status").asString("").equals("accepted"), message.path("code").asString(""),
                        message.path("duplicate").booleanValue(), message.path("roomVersion").longValue()));
                case "event" -> {
                    lastEvent = message;
                    snapshot = message.path("payload");
                    snapshotVersion = message.path("version").longValue();
                }
                case "error" -> problem = message.path("code").asString("");
                default -> { }
            }
            notifyAll();
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        closed.complete(code);
        return null;
    }

    private static <T> T wait(CompletableFuture<T> future) {
        return future.orTimeout(10, TimeUnit.SECONDS).join();
    }
}
