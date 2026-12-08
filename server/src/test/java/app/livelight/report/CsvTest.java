package app.livelight.report;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CsvTest {

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+1", "-1", "@SUM(A1)", "\t=1", " =1", "＝1", "\r=1", " =1"})
    void aNameCannotBecomeAFormula(String name) {
        assertThat(Csv.cell(name).replace("\"", "")).startsWith("'");
    }

    @Test
    void ordinaryTextAndNumbersAreLeftAlone() {
        assertThat(Csv.cell("नेहा 🎉 O’Brien")).isEqualTo("नेहा 🎉 O’Brien");
        assertThat(Csv.cell(-5)).isEqualTo("-5");
        assertThat(Csv.cell(null)).isEmpty();
        assertThat(Csv.cell("a,\"b\"\nc")).isEqualTo("\"a,\"\"b\"\"\nc\"");
    }
}
