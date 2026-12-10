package app.livelight;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalManagementPort;

import app.livelight.support.ServerTest;

/** P4-001 and P4-003: metrics reach Prometheus on the private listener only, and stay true whoever scrapes what. */
class ObservabilityTest extends ServerTest {

    /** HTTP/1.1 as Prometheus scrapes: Java's default asks to upgrade to h2c, which the origin check treats like a WebSocket. */
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    @LocalManagementPort
    int managementPort;

    private static HttpResponse<String> get(int port, String path) {
        try {
            return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10)).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void prometheusScrapesTheManagementPortAndNothingElseIsOpen() {
        assertThat(managementPort).isPositive().isNotEqualTo(port);
        HttpResponse<String> scrape = get(managementPort, "/actuator/prometheus");
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains("livelight_outbox_pending", "livelight_outbox_oldest_age_seconds", "hikaricp_connections_active",
                "jvm_memory_used_bytes", "replica=\"", "livelight_room_lock_wait_seconds_bucket", "livelight_snapshot_load_seconds_bucket");

        // The application port, which nginx and Caddy forward to: health, and only UP or DOWN.
        HttpResponse<String> health = get(port, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"status\":\"UP\"").doesNotContain("components", "details");
        for (String path : List.of("/actuator/prometheus", "/actuator/metrics", "/actuator/env", "/actuator", "/actuator/heapdump"))
            assertThat(get(port, path).statusCode()).as(path).isIn(403, 404);
        // Nothing but health and prometheus exists on the private port either.
        for (String path : List.of("/actuator/env", "/actuator/configprops", "/actuator/heapdump", "/actuator/loggers", "/actuator/beans",
                "/actuator/threaddump", "/actuator/metrics", "/actuator/shutdown"))
            assertThat(get(managementPort, path).statusCode()).as(path).isIn(403, 404);
    }

    @Test
    void theOldestNoticeAgeIsFreshWhenItIsTheOnlyMetricScraped() throws InterruptedException {
        // A notice the relay keeps failing to send: written 40 seconds ago and pushed into the future, as a failed claim leaves it.
        long id = jdbc.sql("""
                INSERT INTO outbox (room_id, room_version, kind, created_at, available_at)
                VALUES (?, 1, 'ROOM', clock_timestamp() - interval '40 seconds', clock_timestamp() + interval '1 hour') RETURNING id""")
                .param(UUID.randomUUID()).query(Long.class).single();
        try {
            double age = 0;
            for (int i = 0; i < 50 && age < 40; i++) {
                // Only the age: before Phase 5 it was refreshed as a side effect of reading the pending count.
                String body = get(managementPort, "/actuator/prometheus?includedNames=livelight_outbox_oldest_age_seconds").body();
                assertThat(body).doesNotContain("livelight_outbox_pending");
                Matcher m = Pattern.compile("(?m)^livelight_outbox_oldest_age_seconds\\{[^}]*} ([0-9.eE+-]+)$").matcher(body);
                if (m.find()) age = Double.parseDouble(m.group(1));
                if (age < 40) Thread.sleep(200);
            }
            assertThat(age).isBetween(40.0, 120.0);
        } finally {
            jdbc.sql("DELETE FROM outbox WHERE id = ?").param(id).update();
        }
    }
}
