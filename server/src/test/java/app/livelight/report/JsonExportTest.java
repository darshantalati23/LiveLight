package app.livelight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringWriter;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/** A JSON download that fails halfway must not look finished (review of Phase 5's streamed exports). */
class JsonExportTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aCompleteArrayIsWritten() {
        StringWriter out = new StringWriter();
        ReportService.jsonArray(json, out, line -> {
            line.accept(Map.of("seq", 1));
            line.accept(Map.of("seq", 2));
        });
        assertThat(json.readTree(out.toString()).size()).isEqualTo(2);
    }

    @Test
    void aFailureHalfwayLeavesTheArrayVisiblyUnfinished() {
        StringWriter out = new StringWriter();
        assertThatThrownBy(() -> ReportService.jsonArray(json, out, line -> {
            line.accept(Map.of("seq", 1));
            throw new IllegalStateException("connection lost");
        })).hasMessage("connection lost");
        // Nothing closed the array on the way out, so no reader can mistake this for the whole file.
        assertThat(out.toString().strip()).doesNotEndWith("]");
    }
}
