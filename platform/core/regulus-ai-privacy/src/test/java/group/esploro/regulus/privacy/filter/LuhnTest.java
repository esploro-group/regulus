package group.esploro.regulus.privacy.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Luhn check")
class LuhnTest {

    @Test
    @DisplayName("should accept the worked example 79927398713")
    void shouldAcceptWorkedExample() {
        assertThat(Luhn.isValid("79927398713")).isTrue();
    }

    @Test
    @DisplayName("should reject the worked example with a wrong check digit")
    void shouldRejectWrongCheckDigit() {
        assertThat(Luhn.isValid("79927398710")).isFalse();
    }

    @Test
    @DisplayName("should ignore spaces and dashes")
    void shouldIgnoreSeparators() {
        assertThat(Luhn.isValid("4111 1111 1111 1111")).isTrue();
        assertThat(Luhn.isValid("4111-1111-1111-1111")).isTrue();
        assertThat(Luhn.isValid("3782 822463 10005")).isTrue();
    }

    @Test
    @DisplayName("should accept 15-, 16- and 19-digit test card numbers")
    void shouldAcceptTestCards() {
        assertThat(Luhn.isValid("378282246310005")).isTrue();
        assertThat(Luhn.isValid("4111111111111111")).isTrue();
        assertThat(Luhn.isValid("6011000990139424124")).isTrue();
    }

    @Test
    @DisplayName("should reject numbers that fail the check")
    void shouldRejectInvalidNumbers() {
        assertThat(Luhn.isValid("4111 1111 1111 1112")).isFalse();
        assertThat(Luhn.isValid("1734264000000")).isFalse();
    }

    @Test
    @DisplayName("should reject null, empty, single digits and other characters")
    void shouldRejectMalformedInput() {
        assertThat(Luhn.isValid(null)).isFalse();
        assertThat(Luhn.isValid("")).isFalse();
        assertThat(Luhn.isValid("0")).isFalse();
        assertThat(Luhn.isValid("4111x1111")).isFalse();
    }
}
