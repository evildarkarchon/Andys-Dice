package io.github.evildarkarchon.andysdice.core.look;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 8-bit sRGB colours shared by {@code .diceset} and {@code .tray} files (ADR-0009, ADR-0010): component range
 * validation, strict {@code #rrggbb} parsing and piecewise sRGB-to-linear conversion.
 */
class SrgbColourTest {

    @Test
    void acceptsValidZeroTo255Channels() {
        SrgbColour colour = new SrgbColour(0, 128, 255);

        assertThat(colour.red()).isZero();
        assertThat(colour.green()).isEqualTo(128);
        assertThat(colour.blue()).isEqualTo(255);
    }

    @ParameterizedTest
    @CsvSource({
        "-1, 0, 0",
        "0, -1, 0",
        "0, 0, -1",
        "256, 0, 0",
        "0, 256, 0",
        "0, 0, 256"
    })
    void rejectsChannelsOutsideZeroTo255(int red, int green, int blue) {
        assertThatThrownBy(() -> new SrgbColour(red, green, blue))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0..255");
    }

    @Test
    void parsesSixDigitHexInEitherCase() {
        assertThat(SrgbColour.parse("#000000")).contains(new SrgbColour(0, 0, 0));
        assertThat(SrgbColour.parse("#0a0B0c")).contains(new SrgbColour(10, 11, 12));
        assertThat(SrgbColour.parse("#AbCdEf")).contains(new SrgbColour(0xab, 0xcd, 0xef));
        assertThat(SrgbColour.parse("#FFFFFF")).contains(new SrgbColour(255, 255, 255));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0a0b0c", "#12345", "#1234567", "#12345g", " #123456", "#123456 ", "red"})
    void rejectsTextThatIsNotHashAndSixHexDigits(String text) {
        assertThat(SrgbColour.parse(text)).isEmpty();
    }

    @Test
    void parseRejectsNull() {
        assertThatThrownBy(() -> SrgbColour.parse(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void convertsPiecewiseSrgbToLinearLight() {
        // Known reference points on the IEC 61966-2-1 inverse transfer curve:
        // 0 -> 0, 10 -> (10/255)/12.92 (linear toe, <= 0.04045), 11 -> ((11/255 + 0.055)/1.055)^2.4 (gamma),
        // 188 -> ~0.502886, 255 -> 1.
        SrgbColour endpoints = new SrgbColour(0, 188, 255);
        assertThat(endpoints.linearRed()).isZero();
        assertThat(endpoints.linearGreen()).isCloseTo(0.502886, within(1e-5));
        assertThat(endpoints.linearBlue()).isEqualTo(1.0);

        SrgbColour boundary = new SrgbColour(10, 11, 0);
        assertThat(boundary.linearRed()).isCloseTo(0.00303527, within(1e-7));
        assertThat(boundary.linearGreen()).isCloseTo(0.00334654, within(1e-7));
    }
}
