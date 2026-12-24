package group.esploro.regulus.privacy.config;

import group.esploro.regulus.privacy.filter.JsonPathRedactionFilter.ReplacementStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The configured replacement strategy is read the same way whatever the JVM's default locale.
 */
class PrivacyAutoConfigurationParseStrategyTest {

    private Locale original;

    @BeforeEach
    void saveLocale() {
        original = Locale.getDefault();
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(original);
    }

    @Test
    void lowerCaseNamesParseUnderATurkishDefaultLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));

        // Under tr-TR, "fixed".toUpperCase() is "FİXED" (dotted capital I), which is not an enum constant.
        assertThat(PrivacyAutoConfiguration.parseStrategy("fixed")).isEqualTo(ReplacementStrategy.FIXED);
        assertThat(PrivacyAutoConfiguration.parseStrategy("hash")).isEqualTo(ReplacementStrategy.HASH);
        assertThat(PrivacyAutoConfiguration.parseStrategy("token")).isEqualTo(ReplacementStrategy.TOKEN);
        assertThat(PrivacyAutoConfiguration.parseStrategy("empty")).isEqualTo(ReplacementStrategy.EMPTY);
    }

    @Test
    void namesParseCaseInsensitively() {
        assertThat(PrivacyAutoConfiguration.parseStrategy("Fixed")).isEqualTo(ReplacementStrategy.FIXED);
        assertThat(PrivacyAutoConfiguration.parseStrategy("MASK")).isEqualTo(ReplacementStrategy.MASK);
    }

    @Test
    void unknownOrMissingNamesFallBackToMask() {
        assertThat(PrivacyAutoConfiguration.parseStrategy("shred")).isEqualTo(ReplacementStrategy.MASK);
        assertThat(PrivacyAutoConfiguration.parseStrategy(null)).isEqualTo(ReplacementStrategy.MASK);
    }
}
