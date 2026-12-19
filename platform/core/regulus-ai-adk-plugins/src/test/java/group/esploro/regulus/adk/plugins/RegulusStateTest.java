package group.esploro.regulus.adk.plugins;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusStateTest {

    // Keep this table identical to test_float_attributes_match_javas_double_tostring
    // and the boolean cases in adapters/python/tests/test_client.py.
    static Stream<Arguments> attributeValues() {
        return Stream.of(
                Arguments.of(1e20, "1.0E20"),
                Arguments.of(0.0001, "1.0E-4"),
                Arguments.of(Double.NaN, "NaN"),
                Arguments.of(Double.POSITIVE_INFINITY, "Infinity"),
                Arguments.of(Double.NEGATIVE_INFINITY, "-Infinity"),
                Arguments.of(1.5, "1.5"),
                Arguments.of(0.001, "0.001"),
                Arguments.of(1e7, "1.0E7"),
                Arguments.of(1000000.0, "1000000.0"),
                Arguments.of(100.0, "100.0"),
                Arguments.of(-0.0, "-0.0"),
                Arguments.of(2.5e-5, "2.5E-5"),
                Arguments.of(12345678.9, "1.23456789E7"),
                Arguments.of(-1e20, "-1.0E20"),
                Arguments.of(true, "true"),
                Arguments.of(false, "false"));
    }

    @ParameterizedTest(name = "attribute text: {0} -> {1}")
    @MethodSource("attributeValues")
    void attributeTextMatchesPythonAdapter(Object value, String expected) {
        assertThat(RegulusState.read(Map.of("regulus.attr.x", value)).build().attributes())
                .containsExactly(Map.entry("x", expected));
    }
}
