package app.livelight.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A stand-in for one person's browser: its own cookies, its own address, real HTTP and real sockets. */
public class Browser {

    static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public record Response(int status, JsonNode body, String text, String setCookie) {
        public String code() {
            return body.path("code").asString("");
        }
    }

    public final Map<String, String> cookies = new TreeMap<>();
    public String origin;
    private final int port;
    public String address;

    public Browser(int port) {
        this.port = port;
        this.origin = "http://localhost:" + port;
        var random = ThreadLocalRandom.current();
        this.address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(256);
    }

    /** The same person after the server came back on another port. */
    public Browser movedTo(int newPort) {
        Browser moved = new Browser(newPort);
        moved.cookies.putAll(cookies);
        return moved;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(JsonNode json) {
        return JSON.convertValue(json, Map.class);
    }

    public Response get(String path) {
        return send(request(path).GET());
    }

    public Response post(String path, Object body) {
        return send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : JSON.writeValueAsString(body))));
    }

    public Response put(String path, Object body) {
        return send(request(path).header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
    }

    public Response delete(String path) {
        return send(request(path).DELETE());
    }

    /** Plain text, for downloads. */
    public String download(String path) {
        try {
            return HTTP.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Response join(String code, String name) {
        return post("/rooms/" + code + "/participants", Map.of("name", name));
    }

    public Live live(String code, String role) {
        return new Live(code, HTTP.newWebSocketBuilder(), URI.create("ws://localhost:" + port + "/api/v1/rooms/" + code + "/live?role=" + role),
                origin, cookieHeader());
    }

    private HttpRequest.Builder request(String path) {
        // Long enough for a request that waits out a lost database (30 s), short enough that a hang fails the test.
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path)).timeout(java.time.Duration.ofSeconds(60))
                .header("X-Real-IP", address);
        if (origin != null) builder.header("Origin", origin);
        if (!cookies.isEmpty()) builder.header("Cookie", cookieHeader());
        return builder;
    }

    private String cookieHeader() {
        return cookies.entrySet().stream().map(c -> c.getKey() + "=" + c.getValue()).collect(Collectors.joining("; "));
    }

    private Response send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> r = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            String setCookie = r.headers().firstValue("Set-Cookie").orElse("");
            if (!setCookie.isEmpty()) {
                String[] pair = setCookie.split(";")[0].split("=", 2);
                cookies.put(pair[0], pair[1]);
            }
            return new Response(r.statusCode(), r.body().isEmpty() ? JSON.createObjectNode() : JSON.readTree(r.body()), r.body(), setCookie);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
