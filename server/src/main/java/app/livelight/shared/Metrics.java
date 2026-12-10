package app.livelight.shared;

import java.time.Duration;

/**
 * Shared histogram buckets, so every latency in LiveLight can be compared on one scale and
 * added up across replicas in Prometheus (histogram_quantile over summed buckets).
 * Percentiles computed inside each replica could not be combined; buckets can.
 *
 * Fixed, explicit buckets keep each timer to about fifteen series, instead of the
 * seventy-odd that Micrometer's automatic histogram would publish.
 */
public final class Metrics {

    public static final Duration[] LATENCY_BUCKETS = millis(1, 2, 5, 10, 20, 35, 50, 75, 100, 150, 250, 500, 1_000, 2_500, 5_000, 10_000);

    /** Bytes of one serialised message: from a public screen's ~1 KB to the largest host desks. */
    public static final double[] SIZE_BUCKETS = {512, 1_024, 2_048, 4_096, 8_192, 16_384, 32_768, 65_536, 131_072, 262_144};

    private static Duration[] millis(long... values) {
        Duration[] out = new Duration[values.length];
        for (int i = 0; i < values.length; i++) out[i] = Duration.ofMillis(values[i]);
        return out;
    }

    private Metrics() {
    }
}
