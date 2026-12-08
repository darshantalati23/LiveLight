package app.livelight.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import app.livelight.shared.Rejection;

class DisplayNameTest {

    @Test
    void spacingCaseAndWidthDoNotMakeANameDifferent() {
        assertThat(DisplayName.of("  Asha \t Rao ").text()).isEqualTo("Asha Rao");
        assertThat(DisplayName.of("ASHA RAO").key()).isEqualTo(DisplayName.of("asha rao").key());
        assertThat(DisplayName.of("Ａｓｈａ").key()).isEqualTo("asha");
    }

    @Test
    void invisibleCharactersCannotImitateAnotherName() {
        assertThat(DisplayName.of("As‍ha").key()).isEqualTo("asha");
        assertThat(DisplayName.of("‮Asha").text()).isEqualTo("Asha");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "A", "​​​", "abcdefghijklmnopqrstuvwxy"})
    void emptyAndOverlongNamesAreRefused(String name) {
        assertThatThrownBy(() -> DisplayName.of(name)).isInstanceOf(Rejection.class);
    }
}
