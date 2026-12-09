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
}
