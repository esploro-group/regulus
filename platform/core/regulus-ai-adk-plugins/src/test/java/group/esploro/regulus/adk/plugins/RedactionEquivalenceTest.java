package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.privacy.filter.PiiPatternFilter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/** Fixed outputs from before the redaction optimisations, independent of the live patterns. */
class RedactionEquivalenceTest {
    private static final Redactor ADK = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.values())
            .build().redactor();
    private static final PiiPatternFilter FILTER = new PiiPatternFilter();

    private record Example(String input, String adk, String filter) {}

    private static final List<Example> EXAMPLES = List.of(
            new Example("BE68 5390 0754 7034 then", "<IBAN_1> then", "[IBAN:redacted] then"),
            new Example("BARCGB22", "<BIC_1>", "[BIC:redacted]"),
            new Example("12-34-56", "<SORT_CODE_1>", "[SORT:**-**-**]"),
            new Example("31926819", "<UK_ACCOUNT_NUMBER_1>", "[ACCT:********]"),
            new Example("AB123456C", "<NINO_1>", "[NINO:redacted]"),
            new Example("SW1A 1AA", "<UK_POSTCODE_1>", "[POST:redacted]"),
            new Example("test@example.org", "<EMAIL_1>", "[EMAIL:redacted]"),
            new Example("943 476 5919", "<NHS_NUMBER_1>", "943 476 5919"),
            new Example("4111 1111 1111 1111", "4111 1111 1111 1111", "[CARD:****-****-****-****]"),
            new Example("07700 900123", "07700 900123", "[PHONE:redacted]"),
            new Example("01/02/1990", "01/02/1990", "[DOB:**/**/****]"),
            // ADK takes the longest match at the same offset. The filter replaces the NINO first.
            new Example("AB123456C@example.org", "<EMAIL_2>", "[NINO:redacted]@example.org"),
            // The plus sign starts the adjacent second address.
            new Example("a@b.co+z@d.co", "<EMAIL_3><EMAIL_4>", "[EMAIL:redacted][EMAIL:redacted]"),
            new Example("BE68 5390 0754 7043", "BE68 5390 0754 7043", "BE68 5390 0754 7043"),
            new Example("test@example.org", "<EMAIL_1>", "[EMAIL:redacted]"));

    static Stream<Arguments> transcripts() {
        var cases = Stream.<Arguments>builder();
        for (String separator : List.of(" | ", ", ", "\r\n", "\n", "\t", " — ", "; ", " / ")) {
            for (int copies : List.of(1, 2, 7, 32)) {
                for (String prefix : List.of("", "Review: ", "مراجعة: ", "Café 📋 ")) {
                    cases.add(Arguments.of(separator, copies, prefix));
                }
            }
        }
        return cases.build();
    }

    @ParameterizedTest(name = "Transcript {index}")
    @MethodSource("transcripts")
    void preservesBothOutputsByteForByte(String separator, int copies, String prefix) {
        String input = (prefix + String.join(separator, EXAMPLES.stream().map(Example::input).toList()) + "\n").repeat(copies);
        String expectedAdk = (prefix + String.join(separator, EXAMPLES.stream().map(Example::adk).toList()) + "\n").repeat(copies);
        String expectedFilter = (prefix + String.join(separator, EXAMPLES.stream().map(Example::filter).toList()) + "\n").repeat(copies);

        var adk = ADK.redact(input);
        var filter = FILTER.redact(input);
        assertArrayEquals(expectedAdk.getBytes(UTF_8), adk.text().getBytes(UTF_8), "ADK");
        assertArrayEquals(expectedFilter.getBytes(UTF_8), filter.redactedContent().getBytes(UTF_8), "PiiPatternFilter");
        assertThat(adk.counts()).hasSize(8);
        assertThat(adk.total()).isEqualTo(12 * copies);
        assertThat(filter.redactedFields().stream().map(field -> field.path()).distinct().count()).isEqualTo(10);
        assertThat(filter.redactionCount()).isEqualTo(14 * copies);
    }
}
