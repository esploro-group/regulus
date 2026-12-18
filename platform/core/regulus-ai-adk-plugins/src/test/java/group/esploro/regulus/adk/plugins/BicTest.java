package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class BicTest {

    @ParameterizedTest(name = "valid BIC: {0}")
    @ValueSource(strings = {"DEUTDEFF", "DEUTDEFFXXX", "NWBKGB2L"})
    void acceptsRealBics(String bic) {
        assertThat(Bic.isValid(bic)).isTrue();
    }

    @Test
    void acceptsKosovoCountryCode() {
        assertThat(Bic.isValid("XKPPGB2L")).isTrue();
    }

    @ParameterizedTest(name = "ordinary word rejected: {0}")
    @ValueSource(strings = {
            "PASSWORD",  // WO is not a country code
            "TRANSFER",  // SF is not a country code
            "REFERENCE"  // RE is not a country code
    })
    void rejectsOrdinaryWords(String word) {
        assertThat(Bic.isValid(word)).isFalse();
    }

    @ParameterizedTest(name = "known limit, still passes: {0}")
    @ValueSource(strings = {
            "TERMINAL",  // IN = India
            "CUSTOMER"   // OM = Oman
    })
    void countryCodeCheckHasLimits(String word) {
        assertThat(Bic.isValid(word)).isTrue();
    }

    @ParameterizedTest(name = "malformed: {0}")
    @ValueSource(strings = {"DEUTDE", "DEUTDEFFF", "", "12345678"})
    void rejectsMalformed(String value) {
        assertThat(Bic.isValid(value)).isFalse();
    }

    @Test
    void rejectsNull() {
        assertThat(Bic.isValid(null)).isFalse();
    }

    @Test
    void redactorLeavesOrdinaryWordsUnmasked() {
        Redactor redactor = RegulusPrivacyPlugin
                .withPatterns(RegulusPrivacyPlugin.BuiltInPattern.BIC)
                .build()
                .redactor();

        RedactionResult real = redactor.redact("bank DEUTDEFFXXX sent it");
        assertThat(real.text()).contains("<BIC_1>").doesNotContain("DEUTDEFFXXX");
        assertThat(real.counts()).containsEntry("BIC", 1);

        RedactionResult word = redactor.redact("the PASSWORD was changed");
        assertThat(word.text()).contains("PASSWORD").doesNotContain("<BIC");
        assertThat(word.changed()).isFalse();
    }
}
