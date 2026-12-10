package app.livelight.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import app.livelight.support.ServerTest;
import tools.jackson.databind.json.JsonMapper;

class BusTest extends ServerTest {

    @Autowired
    private Bus bus;
    @Autowired
    private JsonMapper json;

    /**
     * After a failed Redis command a replica skips Redis for a few seconds. Hearing its own
     * heartbeat proves Redis works again, and must end that wait at once: until Phase 5 a player
     * who connected in those seconds was never written to presence, so other replicas' hosts
     * saw them as away until the next refresh.
     */
    @Test
    void hearingItsOwnHeartbeatEndsTheWaitAfterAFailure() {
        bus.redisFailed();
        bus.received(json.writeValueAsString(new Bus.Notice("BEAT", null, 0, bus.me(), 0)));
        assertThat(bus.redisUsable()).isTrue();
    }
}
