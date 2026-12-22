package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.privacy.UkAccountNumber;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class UkAccountNumberTest {

    @ParameterizedTest(name = "account number kept: {0}")
    @ValueSource(strings = {"12345678", "31926457"})
    void acceptsAccountNumbers(String value) {
        assertThat(UkAccountNumber.isValid(value)).isTrue();
    }

    @ParameterizedTest(name = "compact date rejected: {0}")
    @ValueSource(strings = {"20261214", "19991231", "19000101", "20991231"})
    void rejectsCompactDates(String value) {
        assertThat(UkAccountNumber.isValid(value)).isFalse();
    }

    @ParameterizedTest(name = "not a real date, still an account number: {0}")
    @ValueSource(strings = {"20260230", "20261301", "00000000", "21000101", "18991231"})
    void acceptsNonDatesAndOutOfRangeYears(String value) {
        assertThat(UkAccountNumber.isValid(value)).isTrue();
    }

    @Test
    void ignoresNonEightDigitInput() {
        assertThat(UkAccountNumber.isValid("1234567")).isTrue();
        assertThat(UkAccountNumber.isValid(null)).isTrue();
    }

    @Test
    void redactorMasksAccountNumbersButNotDates() {
        Redactor redactor = RegulusPrivacyPlugin
                .withPatterns(RegulusPrivacyPlugin.BuiltInPattern.UK_ACCOUNT_NUMBER)
                .build()
                .redactor();

        RedactionResult account = redactor.redact("account 12345678");
        assertThat(account.text()).contains("<UK_ACCOUNT_NUMBER_1>").doesNotContain("12345678");
        assertThat(account.counts()).containsEntry("UK_ACCOUNT_NUMBER", 1);

        RedactionResult date = redactor.redact("statement dated 20261214");
        assertThat(date.text()).contains("20261214").doesNotContain("<UK_ACCOUNT_NUMBER");
        assertThat(date.changed()).isFalse();

        RedactionResult fakeDate = redactor.redact("account 20260230");
        assertThat(fakeDate.text()).contains("<UK_ACCOUNT_NUMBER_1>");
    }
}
