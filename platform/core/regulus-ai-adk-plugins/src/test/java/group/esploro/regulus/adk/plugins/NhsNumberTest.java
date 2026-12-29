package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.privacy.patterns.NhsNumber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class NhsNumberTest {

    @ParameterizedTest(name = "valid NHS number: {0}")
    @ValueSource(strings = {"9434765919", "943 476 5919", "943\t476\t5919", "943\n476\n5919"})
    void acceptsValidNumber(String value) {
        assertThat(NhsNumber.isValid(value)).isTrue();
    }

    @ParameterizedTest(name = "invalid NHS number: {0}")
    @ValueSource(strings = {
            "9434765918",   // wrong check digit
            "943 476 5918", // wrong check digit, spaced
            "1234567890",   // fails modulus-11
            "12345",        // wrong length
            "943-476-5919", // unsupported separator
            ""
    })
    void rejectsInvalidNumber(String value) {
        assertThat(NhsNumber.isValid(value)).isFalse();
    }

    @Test
    void rejectsNull() {
        assertThat(NhsNumber.isValid(null)).isFalse();
    }

    @Test
    void helperCoversElevenToZeroAndTenToInvalidCases() {
        // Find numbers whose raw check computes to 11 (=> 0) and to 10 (=> invalid),
        // so both special branches of 11-(sum%11) are exercised.
        boolean sawElevenToZero = false;
        boolean sawTenToInvalid = false;
        for (int i = 0; i < 100000 && !(sawElevenToZero && sawTenToInvalid); i++) {
            String nine = String.format("%09d", i);
            int sum = 0;
            for (int p = 0; p < 9; p++) sum += (nine.charAt(p) - '0') * (10 - p);
            int check = 11 - (sum % 11);
            if (check == 11) {
                assertThat(NhsNumber.isValid(nine + "0")).isTrue();
                sawElevenToZero = true;
            } else if (check == 10) {
                assertThat(NhsNumber.isValid(nine + "0")).isFalse();
                sawTenToInvalid = true;
            }
        }
        assertThat(sawElevenToZero).as("11->0 branch reached").isTrue();
        assertThat(sawTenToInvalid).as("10->invalid branch reached").isTrue();
    }

    @Test
    void redactorOnlyMasksNumbersPassingTheCheck() {
        Redactor redactor = RegulusPrivacyPlugin
                .withPatterns(RegulusPrivacyPlugin.BuiltInPattern.NHS_NUMBER)
                .build()
                .redactor();

        RedactionResult valid = redactor.redact("patient 943 476 5919 was seen");
        assertThat(valid.text()).contains("<NHS_NUMBER_1>").doesNotContain("943 476 5919");
        assertThat(valid.counts()).containsEntry("NHS_NUMBER", 1);

        RedactionResult invalid = redactor.redact("reference 943 476 5918 is not an NHS number");
        assertThat(invalid.text()).contains("943 476 5918").doesNotContain("<NHS_NUMBER");
        assertThat(invalid.changed()).isFalse();
    }

    @Test
    void redactorMasksNumbersGroupedWithTabsOrNewlines() {
        Redactor redactor = RegulusPrivacyPlugin
                .withPatterns(RegulusPrivacyPlugin.BuiltInPattern.NHS_NUMBER)
                .build()
                .redactor();

        for (String number : new String[] {"943\t476\t5919", "943\n476\n5919"}) {
            RedactionResult result = redactor.redact("patient " + number + " was seen");
            assertThat(result.text()).contains("<NHS_NUMBER_1>").doesNotContain(number);
            assertThat(result.counts()).containsEntry("NHS_NUMBER", 1);
        }
    }
}
