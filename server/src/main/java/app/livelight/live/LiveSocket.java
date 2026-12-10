package app.livelight.live;

import java.time.Clock;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import org.springframework.web.util.UriComponentsBuilder;

import app.livelight.command.Command;
import app.livelight.command.CommandGateway;
import app.livelight.command.CommandResult;
import app.livelight.shared.Metrics;
import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Turns socket messages into commands and results into acknowledgements. See docs/ws-protocol.md. */
@Component
class LiveSocket extends TextWebSocketHandler {

    private static final String CONNECTION = "connection";
    private static final String ACCESS = "access";

    record Ack(int v, String kind, UUID commandId, String status, RejectionCode code, String detail, boolean duplicate,
               long roomVersion, long serverTime) {
    }

    record Problem(int v, String kind, String code, String detail) {
    }

    private final CommandGateway gateway;
    private final RoomPublisher publisher;
    private final JsonMapper json;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Timer writes;

    LiveSocket(CommandGateway gateway, RoomPublisher publisher, JsonMapper json, Clock clock, MeterRegistry meters) {
        this.gateway = gateway;
        this.publisher = publisher;
        this.json = json;
        this.clock = clock;
        this.meters = meters;
        this.writes = Timer.builder("livelight.websocket.write").description("Writing one message to a client's socket")
                .serviceLevelObjectives(Metrics.LATENCY_BUCKETS).register(meters);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
        // Browsers hide the HTTP status of a failed handshake, so a refusal is sent as a close code.
        if (socket.getAttributes().get(ACCESS) instanceof LiveAccess.Grant grant) {
            ClientConnection connection = new ClientConnection(socket, grant, writes);
            socket.getAttributes().put(CONNECTION, connection);
            publisher.connect(connection);
        } else {
            socket.close((CloseStatus) socket.getAttributes().get(ACCESS));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        if (!(socket.getAttributes().get(CONNECTION) instanceof ClientConnection connection)) return;
        connection.heard();
        Command command;
        try {
            command = parse(message.getPayload(), connection.grant.room().code());
        } catch (JacksonException | IllegalArgumentException e) {
            if (connection.overCommandLimit()) connection.close(ClientConnection.TOO_SLOW);
            else connection.send(json.writeValueAsString(new Problem(1, "error", "MALFORMED", "That is not a version 1 command for this room")));
            return;
        }
        CommandResult result;
        if (connection.overCommandLimit()) result = CommandResult.refused(RejectionCode.RATE_LIMITED);
        else if (connection.grant.session() == null) result = CommandResult.refused(RejectionCode.UNAUTHORIZED);
        else result = gateway.execute(connection.grant.session(), command);
        connection.send(json.writeValueAsString(new Ack(1, "ack", command.id(), result.accepted() ? "accepted" : "rejected",
                result.rejection(), result.detail(), result.duplicate(), result.roomVersion(), clock.millis())));
    }

    private Command parse(String text, String roomCode) {
        JsonNode message = json.readTree(text);
        if (message.path("v").asInt(0) != 1 || !message.path("type").isString() || !roomCode.equals(message.path("room").asString("")))
            throw new IllegalArgumentException();
        JsonNode payload = message.path("payload");
        return new Command(UUID.fromString(message.path("id").asString("")), message.path("type").stringValue(),
                message.hasNonNull("attemptId") ? UUID.fromString(message.path("attemptId").asString("")) : null,
                payload.isObject() ? payload : json.createObjectNode());
    }

    @Override
    protected void handlePongMessage(WebSocketSession socket, PongMessage message) {
        if (socket.getAttributes().get(CONNECTION) instanceof ClientConnection connection) connection.heard();
    }

    private static final Set<Integer> CLOSE_CODES = Set.of(1000, 1001, 1002, 1003, 1006, 1007, 1008, 1009, 1011, 1012,
            4401, 4403, 4404, 4408, 4429);

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        // By close code only, never who or which room. A client chooses its own code (3000 to 4999),
        // so only the codes LiveLight and the WebSocket standard use become labels; anything else is "other".
        meters.counter("livelight.websocket.closed", "code", CLOSE_CODES.contains(status.getCode()) ? String.valueOf(status.getCode()) : "other").increment();
        if (socket.getAttributes().get(CONNECTION) instanceof ClientConnection connection) {
            connection.stopped();
            publisher.disconnect(connection);
        }
    }

    /** Runs during the HTTP handshake, while the cookies are available. */
    private record AccessInterceptor(LiveAccess access) implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) {
            String[] path = request.getURI().getPath().split("/");
            String role = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("role");
            try {
                attributes.put(ACCESS, access.check(((ServletServerHttpRequest) request).getServletRequest(), path[path.length - 2], role));
            } catch (Rejection e) {
                attributes.put(ACCESS, switch (e.code) {
                    case NOT_FOUND -> RoomPublisher.NO_SUCH_ROOM;
                    case SPECTATORS_OFF -> new CloseStatus(4403, "Spectating is off");
                    case RATE_LIMITED -> ClientConnection.TOO_MANY;
                    default -> RoomPublisher.UNAUTHORIZED;
                });
            }
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception e) {
        }
    }

    @Configuration
    @EnableWebSocket
    static class Config implements WebSocketConfigurer {

        private final LiveSocket socket;
        private final LiveAccess access;

        Config(LiveSocket socket, LiveAccess access) {
            this.socket = socket;
            this.access = access;
        }

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            // OriginFilter has already refused foreign origins before this point.
            registry.addHandler(socket, "/api/v1/rooms/*/live").addInterceptors(new AccessInterceptor(access)).setAllowedOriginPatterns("*");
        }

        @Bean
        ServletServerContainerFactoryBean webSocketLimits() {
            var container = new ServletServerContainerFactoryBean();
            // A host can confirm a stage with up to 500 quoted contestant UUIDs in one command.
            container.setMaxTextMessageBufferSize(24 * 1024);
            container.setMaxBinaryMessageBufferSize(1024);
            return container;
        }
    }
}
