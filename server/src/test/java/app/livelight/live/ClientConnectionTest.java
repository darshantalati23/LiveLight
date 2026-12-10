package app.livelight.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

class ClientConnectionTest {

    @Test
    void nothingIsQueuedOrWrittenAfterAccessEnds() throws Exception {
        List<Object> written = new CopyOnWriteArrayList<>();
        CountDownLatch closed = new CountDownLatch(1);
        // A socket that only records what it is given.
        WebSocketSession socket = (WebSocketSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {WebSocketSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> "s";
                    case "sendMessage" -> written.add(args[0]) ? null : null;
                    case "close" -> {
                        closed.countDown();
                        yield null;
                    }
                    default -> null;
                });
        ClientConnection connection = new ClientConnection(socket, null);
        connection.revoke(new CloseStatus(4401));
        // A broadcast that checked the session a moment before the revocation still tries to send.
        connection.send("{\"scores\":\"private\"}");
        connection.ping();
        assertThat(closed.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(300);
        assertThat(written).isEmpty();
        connection.stopped();
    }

    /** A co-host who loses permission to see scores must not then be shown states made for the old permissions. */
    @Test
    void queuedStatesAreDroppedAndAcknowledgementsKept() throws Exception {
        List<String> written = new CopyOnWriteArrayList<>();
        CountDownLatch stuck = new CountDownLatch(1), writing = new CountDownLatch(1);
        // A slow network: the first write hangs until released, so the rest wait in the queue.
        WebSocketSession socket = (WebSocketSession) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {WebSocketSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> "s";
                    case "sendMessage" -> {
                        writing.countDown();
                        stuck.await(5, TimeUnit.SECONDS);
                        written.add(((org.springframework.web.socket.TextMessage) args[0]).getPayload());
                        yield null;
                    }
                    default -> null;
                });
        ClientConnection connection = new ClientConnection(socket, null);
        String state = "{\"v\":1,\"kind\":\"event\",\"type\":\"room.snapshot\",\"payload\":";
        connection.send(state + "1}");
        assertThat(writing.await(2, TimeUnit.SECONDS)).isTrue();
        connection.send(state + "{\"scores\":\"private\"}}");
        connection.send("{\"v\":1,\"kind\":\"ack\",\"commandId\":\"c\"}");
        connection.send(state + "{\"scores\":\"private too\"}}");
        assertThat(connection.queued()).isEqualTo(3);
        connection.dropQueuedSnapshots();
        assertThat(connection.queued()).isEqualTo(1);
        stuck.countDown();
        Thread.sleep(300);
        // The one already being written cannot be recalled; the acknowledgement still arrives.
        assertThat(written).containsExactly(state + "1}", "{\"v\":1,\"kind\":\"ack\",\"commandId\":\"c\"}");
        connection.stopped();
    }
}
