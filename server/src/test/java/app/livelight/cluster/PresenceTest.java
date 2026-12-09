package app.livelight.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import app.livelight.cluster.Presence.Kind;
import app.livelight.support.ServerTest;

/** Presence as other replicas leave it in Redis. The replicas themselves are played in ClusterTest. */
class PresenceTest extends ServerTest {

    @Autowired
    private Presence presence;
    @Autowired
    private DatabaseClock time;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private Bus bus;

    @Test
    void anotherReplicasSocketsCountBeforeThisOneHasHeardFromIt() {
        UUID room = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        String key = "livelight:presence:" + room;
        // Written just now by a replica that has only just started, or that this one has not heard since Redis came back.
        redis.opsForHash().put(key, "newcomer/s1", Presence.entry(Kind.PLAYER, player, time.millis()));
        redis.opsForHash().put(key, "newcomer/s2", Presence.entry(Kind.HOST, null, time.millis()));
        Presence.Room seen = presence.read(room);
        assertThat(seen.players()).containsExactly(player);
        assertThat(seen.organiserHere()).isTrue();
        // Nothing of a live replica is ever removed.
        assertThat(redis.opsForHash().size(key)).isEqualTo(2);
    }

    @Test
    void socketsNoLongerConfirmedAreIgnoredThenForgotten() {
        UUID room = UUID.randomUUID();
        String key = "livelight:presence:" + room;
        long now = time.millis();
        redis.opsForHash().put(key, "dead/s1", Presence.entry(Kind.PLAYER, UUID.randomUUID(), now - Presence.LEASE.toMillis() - 1_000));
        redis.opsForHash().put(key, "dead/s2", Presence.entry(Kind.HOST, null, now - Presence.FORGET_AFTER.toMillis() - 1_000));
        redis.opsForHash().put(key, "odd/s3", "PLAYER:not-an-id");
        redis.opsForHash().put(key, "odd/s4", "PLAYER:not-an-id@" + now);
        redis.opsForHash().put(key, "live/s5", Presence.entry(Kind.PUBLIC, null, now));
        Presence.Room seen = presence.read(room);
        assertThat(seen.players()).isEmpty();
        assertThat(seen.organiserHere()).isFalse();
        assertThat(seen.publicScreens()).isEqualTo(1);
        // Past its lease, kept a while in case its replica is only cut off from Redis. Long dead or unreadable, removed.
        assertThat(redis.opsForHash().keys(key)).containsExactlyInAnyOrder("dead/s1", "odd/s4", "live/s5");
    }

    @Test
    void aNoticeWithPartsMissingIsIgnored() {
        assertThatCode(() -> {
            bus.received("{}");
            bus.received("{\"kind\":\"ROOM\",\"from\":\"someone\"}");
            bus.received("{\"kind\":null,\"from\":null}");
            bus.received("not a notice");
        }).doesNotThrowAnyException();
    }
}
