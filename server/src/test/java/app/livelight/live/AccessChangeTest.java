package app.livelight.live;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.springframework.web.socket.WebSocketSession;

import app.livelight.cluster.Bus;
import app.livelight.cluster.Outbox;
import app.livelight.cluster.Presence;
import app.livelight.room.Room;
import app.livelight.session.Session;
import app.livelight.session.SessionService;
import app.livelight.shared.Settings;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * P4-004. A revocation is committed before this replica checks its own sockets. A database
 * error during that check used to reach whoever committed, so a host who removed a co-host
 * was told it failed although it had not. Now the check is retried and the commit stands.
 */
class AccessChangeTest {

    @Test
    void aFailedSocketCheckAfterTheCommitIsRetriedAndNotReported() throws Exception {
        UUID roomId = UUID.randomUUID();
        SnapshotLoader loader = mock(SnapshotLoader.class);
        // No broadcast gets as far as checking sessions, so every check below is the revalidation's own.
        when(loader.load(any(UUID.class), any())).thenThrow(new IllegalStateException("not part of this test"));
        SessionService sessions = mock(SessionService.class);
        Session session = mock(Session.class);
        when(session.tokenHash()).thenReturn("token");
        when(sessions.stillValid(session)).thenReturn(true);
        // The database fails once, right after the commit, then answers that the session has ended.
        when(sessions.stillValid(eq(roomId), anySet()))
                .thenThrow(new DataAccessResourceFailureException("connection lost"))
                .thenReturn(Set.of());
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        when(jdbc.sql(anyString()).param(any()).query(Long.class).single()).thenReturn(1L);
        RoomPublisher publisher = new RoomPublisher(loader, sessions, JsonMapper.builder().build(), Clock.systemUTC(), mock(Outbox.class),
                mock(Bus.class), mock(Presence.class), jdbc, mock(Settings.class), new SimpleMeterRegistry());

        Room room = mock(Room.class);
        when(room.id()).thenReturn(roomId);
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn("s");
        ClientConnection connection = new ClientConnection(socket, new LiveAccess.Grant(room, LiveAccess.Audience.COHOST, session, true));
        publisher.connect(connection);

        TransactionSynchronizationManager.initSynchronization();
        try {
            publisher.accessChangedAfterCommit(roomId);
            // What Spring does once the revocation has committed.
            assertThatCode(() -> TransactionSynchronizationUtils.triggerAfterCommit()).doesNotThrowAnyException();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        // The retry finds the session gone and closes the socket.
        verify(socket, timeout(5_000)).close(RoomPublisher.UNAUTHORIZED);
        // Leaves no channel behind, so no retry keeps running in this JVM.
        publisher.disconnect(connection);
        connection.stopped();
    }
}
