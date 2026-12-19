package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusStateTest {

    // Same value list and expected strings as the Python adapter test
    // (adapters/python/tests/test_client.py, test_float_attributes_match_javas_double_tostring),
    // so the two adapters cannot drift apart. Keep both tables identical.
    static Stream<Arguments> floatAttributes() {
        return Stream.of(
                Arguments.of(1e20, "1.0E20"),
                Arguments.of(0.0001, "1.0E-4"),
                Arguments.of(Double.NaN, "NaN"),
                Arguments.of(Double.POSITIVE_INFINITY, "Infinity"),
                Arguments.of(Double.NEGATIVE_INFINITY, "-Infinity"),
                Arguments.of(1.5, "1.5"),
                Arguments.of(0.001, "0.001"), // lower bound of Java's plain notation
                Arguments.of(1e7, "1.0E7"), // scientific notation starts here
                Arguments.of(1000000.0, "1000000.0"),
                Arguments.of(100.0, "100.0"),
                Arguments.of(-0.0, "-0.0"),
                Arguments.of(2.5e-5, "2.5E-5"),
                Arguments.of(12345678.9, "1.23456789E7"),
                Arguments.of(-1e20, "-1.0E20"));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("floatAttributes")
    void floatAttributesMatchPythonsJavaDoubleToStringTable(double value, String expected) {
        CallContext context = RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + "a", value)).build();

        assertThat(context.attributes()).containsExactly(Map.entry("a", expected));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvFileSource(resources = "/identity-expiries.csv", numLinesToSkip = 1, ignoreLeadingAndTrailingWhitespace = false)
    void identityExpiryMatchesPython(String value, String expected) {
        CallContext context = RegulusState.read(Map.of(RegulusState.IDENTITY_EXPIRES_AT, value)).build();
        assertThat(context.identityExpiresAt().toString()).isEqualTo(expected);
    }

    // Same cases as the Python adapter test (test_state_mapping in
    // adapters/python/tests/test_client.py).
    @Test
    void blankAttributeNamesAreDropped() {
        assertThat(RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX, "x")).build().attributes())
                .isEmpty();
        assertThat(RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + " ", "x")).build().attributes())
                .isEmpty();
        assertThat(RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + "first name", "true"))
                        .build()
                        .attributes())
                .containsExactly(Map.entry("first name", "true"));
    }
}
