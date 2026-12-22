package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.privacy.Bic;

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
        // Characters 5-6 are the country code: XK (Kosovo) is not in the JDK's ISO list.
        assertThat(Bic.isValid("ABCDXK12")).isTrue();
    }

    @ParameterizedTest(name = "ordinary word rejected: {0}")
    @ValueSource(strings = {
            "PASSWORD",  // 8 letters, cc=WO is not an ISO country code
            "TRANSFER",  // 8 letters, cc=SF is not an ISO country code
            "COMPUTER"   // 8 letters, cc=UT is not an ISO country code
    })
    void rejectsOrdinaryWords(String word) {
        // All are 8 letters, so rejection is due to the country code, not the length check.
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
