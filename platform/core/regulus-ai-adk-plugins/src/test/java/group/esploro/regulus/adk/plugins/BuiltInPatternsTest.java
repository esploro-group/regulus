package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class BuiltInPatternsTest {

    @ParameterizedTest(name = "valid NINO: {0}")
    @ValueSource(strings = {
        "AB123456C", "JG103759A", "CE123456D",
        "AB 12 34 56 C", "JG 10 37 59 A", "CE 12 34 56 D"
    })
    void ninoMatchesValid(String nino) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.NINO, nino)).isTrue();
    }

    @ParameterizedTest(name = "case-insensitive NINO: {0}")
    @ValueSource(strings = {"ab123456c", "ab 12 34 56 c", "jG 10 37 59 A"})
    void ninoMatchesLowerCase(String nino) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.NINO, nino)).isTrue();
    }

    @ParameterizedTest(name = "invalid NINO: {0}")
    @ValueSource(strings = {
            "GB123456A", "BG123456A", // GB/BG prefixes are not used (NIM39110)
            "NK123456A", "KN123456A", "TN123456A", "NT123456A", "ZZ123456A", // other excluded prefixes
            "AO123456B",  // O is never used as the second letter (NIM39110)
            "QQ123456C",  // Q is never used as either letter (NIM39110)
            "AB12345C",   // too short
            "AB123456Z",  // final letter must be A-D
            "DB123456C",  // D is never used as first letter (NIM39110)
            "IB123456C",  // I is never used as first letter (NIM39110)
            "GB 12 34 56 C", // excluded prefix in spaced format
            "AB 12 34 56 Z", // invalid final letter
            "AB 12 3456 C"   // incorrect spacing
    })
    void ninoRejectsInvalid(String nino) {
        // Invalid cases follow HMRC National Insurance Manual NIM39110.
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.NINO, nino)).isFalse();
    }

    @Test
    void ibanMatches() {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.IBAN, "GB82WEST12345698765432")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.IBAN, "DE89370400440532013000")).isTrue();
        // ISO 13616-1 paper format (groups of four) and lower-case input.
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.IBAN, "GB82 WEST 1234 5698 7654 32")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.IBAN, "gb82west12345698765432")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.IBAN, "DE89 3704 0044 0532 0130 00")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GB82 WEST 1234 5698 7654 32", "DE89 3704 0044 0532 0130 00", "BE68 5390 0754 7034",
            "gb82west12345698765432", "gB82 WeSt 1234 5698 7654 32", "RU0304452522540817810538091310419"
    })
    void redactsValidIbans(String iban) {
        Redactor redactor = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.IBAN).build().redactor();

        RedactionResult result = redactor.redact("Pay " + iban + ".");

        assertThat(result.text()).isEqualTo("Pay <IBAN_1>.");
        assertThat(result.counts()).containsEntry("IBAN", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GB82 WEST 1234 5698 7654 33", // Wrong checksum.
            "ab12 test case here",         // Ordinary words with an IBAN-like shape.
            "GB88WEST1234569876543",       // Valid checksum, wrong national length.
            "GB00WEST12345698000026",      // Invalid check digits.
            "BE68 5390 0754 7034X"         // No boundary after the valid prefix.
    })
    void ignoresInvalidIbanCandidates(String text) {
        Redactor redactor = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.IBAN).build().redactor();

        RedactionResult result = redactor.redact(text);

        assertThat(result.text()).isEqualTo(text);
        assertThat(result.counts()).isEmpty();
    }

    @Test
    void preservesWordsBetweenIbansAndCountsOnlyValidMatches() {
        Redactor redactor = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.IBAN).build().redactor();

        RedactionResult result = redactor.redact("BE68 5390 0754 7034 then DE89 3704 0044 0532 0130 00, GB82 WEST 1234 5698 7654 33");

        assertThat(result.text()).isEqualTo("<IBAN_1> then <IBAN_2>, GB82 WEST 1234 5698 7654 33");
        assertThat(result.counts()).containsEntry("IBAN", 2);
    }

    @Test
    void customPatternsWithoutValidatorsStillRedact() {
        Redactor redactor = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.IBAN)
                .pattern("REF", Pattern.compile("ref-\\d+")).build().redactor();

        assertThat(redactor.redact("ref-42 BE68 5390 0754 7034 then").text()).isEqualTo("<REF_1> <IBAN_1> then");
    }

    @Test
    void bicMatches() {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.BIC, "DEUTDEFF")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.BIC, "DEUTDEFFXXX")).isTrue();
    }

    @ParameterizedTest(name = "valid sort code: {0}")
    @ValueSource(strings = {"12-34-56", "12 34 56"})
    void sortCodeMatches(String sortCode) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.SORT_CODE, sortCode)).isTrue();
    }

    @ParameterizedTest(name = "not a sort code: {0}")
    @ValueSource(strings = {
            "123456",     // bare form is deliberately not matched (collides with dates)
            "12-34 56",   // mixed separators
            "12 34-56",   // mixed separators
            "171226",     // looks like a six-digit date
            "12/34/56"    // unsupported separator
    })
    void sortCodeRejectsOtherForms(String text) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.SORT_CODE, text)).isFalse();
    }

    @ParameterizedTest(name = "valid postcode: {0}")
    @ValueSource(strings = {
            "SW1A 1AA", "EC1V 9LT", // upper case
            "sw1a 1aa", "Sw1A 1Aa", // lower and mixed case
            "SW1A1AA", "sw1a1aa"    // no space
    })
    void postcodeMatches(String postcode) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.UK_POSTCODE, postcode)).isTrue();
    }

    @ParameterizedTest(name = "not a postcode shape: {0}")
    @ValueSource(strings = {
            "ABC 1XY",   // no digit in the outward code
            "SW1A 1A",   // inward code too short
            "123 456"    // no letters in the inward code
    })
    void postcodeRejectsNonPostcodes(String text) {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.UK_POSTCODE, text)).isFalse();
    }

    @Test
    void findsAdjacentEmailsAfterMalformedCandidatesAndWhitespace() {
        var redactor = RegulusPrivacyPlugin.withPatterns(RegulusPrivacyPlugin.BuiltInPattern.EMAIL)
                .build().redactor();

        var result = redactor.redact("no address\tbad@ here\né%a@b.co+z@d.co and %a@b.co");

        assertThat(result.text()).isEqualTo("no address\tbad@ here\né<EMAIL_1><EMAIL_2> and <EMAIL_1>");
        assertThat(result.counts()).containsEntry("EMAIL", 3);
    }

    @Test
    void customEmailRuleDoesNotRequireAnAtSign() {
        var redactor = RegulusPrivacyPlugin.withPatterns().pattern("EMAIL", Pattern.compile("alias")).build().redactor();

        assertThat(redactor.redact("alias").text()).isEqualTo("<EMAIL_1>");
    }

    @Test
    void emailMatches() {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.EMAIL, "test@example.com")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.EMAIL, "notanemail")).isFalse();
    }

    @Test
    void nhsNumberMatches() {
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.NHS_NUMBER, "9434765919")).isTrue();
        assertThat(matches(RegulusPrivacyPlugin.BuiltInPattern.NHS_NUMBER, "943 476 5919")).isTrue();
    }

    @Test
    void allBuiltinsHaveAPattern() {
        for (RegulusPrivacyPlugin.BuiltInPattern p : RegulusPrivacyPlugin.BuiltInPattern.values()) {
            assertThat(BuiltInPatterns.regex(p))
                    .as("pattern for %s", p)
                    .isNotNull();
        }
    }

    private boolean matches(RegulusPrivacyPlugin.BuiltInPattern p, String text) {
        Pattern regex = BuiltInPatterns.regex(p);
        return regex.matcher(text).find();
    }
}
