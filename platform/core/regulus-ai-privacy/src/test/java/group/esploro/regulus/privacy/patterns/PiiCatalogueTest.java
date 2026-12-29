package group.esploro.regulus.privacy.patterns;

import group.esploro.regulus.privacy.patterns.PiiCatalogue.Entry;
import group.esploro.regulus.privacy.patterns.PiiCatalogue.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PiiCatalogueTest {

    @Test
    void coversEveryIdentifierWithAUniqueRuleAndCitation() {
        assertThat(PiiCatalogue.ALL).hasSize(Identifier.values().length);
        assertThat(PiiCatalogue.ALL.stream().map(Entry::id).toList())
                .containsExactlyInAnyOrderElementsOf(EnumSet.allOf(Identifier.class));
        assertThat(PiiCatalogue.ALL.stream().map(Entry::name).toList())
                .doesNotHaveDuplicates();
        for (Entry entry : PiiCatalogue.ALL) {
            assertThat(entry.source()).as("source for %s", entry.id()).isNotBlank();
            assertThat(entry.mask()).as("mask for %s", entry.id()).isNotBlank();
            assertThat(entry.fieldType()).as("fieldType for %s", entry.id()).isNotBlank();
            assertThat(PiiCatalogue.of(entry.id())).isSameAs(entry);
            assertThat(PiiCatalogue.pattern(entry.id())).isSameAs(entry.pattern());
            assertThat(PiiCatalogue.validator(entry.id())).isSameAs(entry.validator());
        }
    }

    @Test
    void springFilterDefaultsExcludeNhsNumberButKeepFilterOrder() {
        List<Identifier> defaults = PiiCatalogue.filterDefaults().stream().map(Entry::id).toList();
        assertThat(defaults).doesNotContain(Identifier.NHS_NUMBER);
        assertThat(new HashSet<>(defaults)).hasSize(defaults.size());
        assertThat(defaults.get(0)).isEqualTo(Identifier.IBAN);
        assertThat(defaults).contains(Identifier.CARD_NUMBER, Identifier.UK_PHONE, Identifier.DOB_DMY);
    }

    @ParameterizedTest(name = "valid NINO: {0}")
    @ValueSource(strings = {
        "AB123456C", "JG103759A", "CE123456D",
        "AB 12 34 56 C", "JG 10 37 59 A", "CE 12 34 56 D",
        "ab123456c", "ab 12 34 56 c"
    })
    void ninoAcceptsValidFormats(String value) {
        assertThat(finds(Identifier.NINO, value)).isTrue();
        assertThat(PiiCatalogue.of(Identifier.NINO).accepts(value)).isTrue();
    }

    @ParameterizedTest(name = "invalid NINO: {0}")
    @ValueSource(strings = {
        "GB123456A", "BG123456A", "NK123456A", "KN123456A",
        "TN123456A", "NT123456A", "ZZ123456A", // HMRC NIM39110 excluded prefixes
        "AO123456B", "QQ123456C", "DB123456C", "IB123456C",
        "AB12345C", "AB123456Z", "AB 12 3456 C", "AB 12 34 56 Z"
    })
    void ninoRejectsInvalidFormats(String value) {
        assertThat(finds(Identifier.NINO, value)).isFalse();
    }

    @ParameterizedTest(name = "valid sort code: {0}")
    @ValueSource(strings = {"12-34-56", "12 34 56"})
    void sortCodeAcceptsConsistentSeparators(String value) {
        assertThat(finds(Identifier.SORT_CODE, value)).isTrue();
    }

    @ParameterizedTest(name = "not a sort code: {0}")
    @ValueSource(strings = {"123456", "12-34 56", "12 34-56", "171226", "12/34/56"})
    void sortCodeRejectsBareAndMixedSeparators(String value) {
        assertThat(finds(Identifier.SORT_CODE, value)).isFalse();
    }

    @Test
    void checkDigitValidatorsRejectOneDigitOffExamples() {
        // ISO 13616-1 (IBAN), NHS Data Dictionary (modulus-11), ISO/IEC 7812-1 Annex B (Luhn).
        assertValidAndInvalid(Identifier.IBAN, "GB82WEST12345698765432", "GB83WEST12345698765432");
        assertValidAndInvalid(Identifier.NHS_NUMBER, "9434765919", "9434765918");
        assertValidAndInvalid(Identifier.CARD_NUMBER, "4111111111111111", "4111111111111112");
    }

    @Test
    void bicAndAccountValidatorsCutKnownFalsePositives() {
        assertValidAndInvalid(Identifier.BIC, "BARCGB22", "PASSWORD");
        assertValidAndInvalid(Identifier.UK_ACCOUNT_NUMBER, "31926819", "20261214");
    }

    private static void assertValidAndInvalid(Identifier id, String valid, String invalid) {
        Entry entry = PiiCatalogue.of(id);
        assertThat(entry.accepts(valid)).as("valid %s", id).isTrue();
        assertThat(entry.accepts(invalid)).as("invalid %s", id).isFalse();
        assertThat(entry.pattern().matcher(valid).find()).as("regex for %s", id).isTrue();
    }

    private static boolean finds(Identifier id, String value) {
        return PiiCatalogue.pattern(id).matcher(value).find();
    }
}
