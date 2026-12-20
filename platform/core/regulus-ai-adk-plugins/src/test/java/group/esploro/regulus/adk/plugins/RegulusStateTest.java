package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusStateTest {

    private static Object parseScalar(String type, String raw) {
        return switch (type) {
            case "bool" -> switch (raw) {
                case "true" -> Boolean.TRUE;
                case "false" -> Boolean.FALSE;
                default -> throw new IllegalArgumentException("Unexpected bool fixture: " + raw);
            };
            case "int" -> Integer.valueOf(raw);
            case "float" -> Double.valueOf(raw);
            default -> throw new IllegalArgumentException("Unexpected scalar fixture type: " + type);
        };
    }

    @ParameterizedTest(name = "{0}({1}) -> {2}")
    @CsvFileSource(resources = "/state-scalars.csv", numLinesToSkip = 1)
    void scalarAttributesMatchPython(String type, String raw, String expected) {
        Object value = parseScalar(type, raw);
        CallContext context = RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + "a", value)).build();

        assertThat(context.attributes()).containsExactly(Map.entry("a", expected));
    }

    @ParameterizedTest(name = "{0}({1}) -> {2}")
    @CsvFileSource(resources = "/state-scalars.csv", numLinesToSkip = 1)
    void plainFieldsMatchPython(String type, String raw, String expected) {
        Object value = parseScalar(type, raw);
        CallContext context = RegulusState.read(Map.of(
                RegulusState.PURPOSE_CODE, value,
                RegulusState.SUBJECT_ID, value,
                RegulusState.TENANT_ID, value,
                RegulusState.REGION, value)).build();

        assertThat(context.purposeCode()).isEqualTo(expected);
        assertThat(context.subjectId()).isEqualTo(expected);
        assertThat(context.tenantId()).isEqualTo(expected);
        assertThat(context.region()).isEqualTo(expected);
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
