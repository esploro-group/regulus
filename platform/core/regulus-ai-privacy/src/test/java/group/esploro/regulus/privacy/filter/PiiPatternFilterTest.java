package group.esploro.regulus.privacy.filter;

import group.esploro.regulus.privacy.model.RedactionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PII Pattern Filter")
class PiiPatternFilterTest {

    private PiiPatternFilter filter;

    @BeforeEach
    void setUp() {
        filter = new PiiPatternFilter();
    }

    @Test
    @DisplayName("should have correct filter name")
    void shouldHaveCorrectName() {
        assertThat(filter.getName()).isEqualTo("pii-pattern");
    }

    @Test
    @DisplayName("should support all content types")
    void shouldSupportAllContentTypes() {
        assertThat(filter.supports("text/plain")).isTrue();
        assertThat(filter.supports("application/json")).isTrue();
    }

    @Nested
    @DisplayName("UK Sort Code")
    class UkSortCode {

        @Test
        @DisplayName("should redact sort code")
        void shouldRedactSortCode() {
            String content = "Sort code: 12-34-56";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).contains("[SORT:**-**-**]");
            assertThat(result.redactedContent()).doesNotContain("12-34-56");
        }
    }

    @Nested
    @DisplayName("Payment Card Number")
    class PaymentCard {

        @Test
        @DisplayName("should redact card number with dashes")
        void shouldRedactCardWithDashes() {
            String content = "Card: 4111-1111-1111-1111";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).contains("[CARD:****-****-****-****]");
        }

        @Test
        @DisplayName("should redact card number with spaces")
        void shouldRedactCardWithSpaces() {
            String content = "Card: 4111 1111 1111 1111";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
        }

        @Test
        @DisplayName("should redact 15-digit Amex number in 4-6-5 format")
        void shouldRedactAmexGrouped() {
            String content = "Card: 3782 822463 10005";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).contains("[CARD:****-****-****-****]");
        }

        @Test
        @DisplayName("should redact 15-digit and 19-digit plain card numbers")
        void shouldRedactPlainNon16DigitCards() {
            assertThat(filter.redact("Card: 378282246310005").hasRedactions()).isTrue();
            assertThat(filter.redact("Card: 6011000990139424124").hasRedactions()).isTrue();
        }

        @Test
        @DisplayName("should not redact a 16-digit number that fails the Luhn check")
        void shouldNotRedactLuhnFailure() {
            // Same shape as a Visa test card, but the check digit is wrong,
            // so it cannot be a real card number.
            RedactionResult result = filter.redact("Card: 4111 1111 1111 1112");

            assertThat(result.redactedContent()).doesNotContain("[CARD:");
            assertThat(result.redactedContent()).contains("4111 1111 1111 1112");
        }

        @Test
        @DisplayName("should not redact a 13-digit epoch-millisecond timestamp")
        void shouldNotRedactEpochMillis() {
            // 1734264000000 is a timestamp, not a card: it fails the Luhn check.
            RedactionResult result = filter.redact("ts=1734264000000");

            assertThat(result.hasRedactions()).isFalse();
            assertThat(result.redactedContent()).isEqualTo("ts=1734264000000");
        }

        @Test
        @DisplayName("should not treat a 10-digit number as a card")
        void shouldNotRedactTenDigitNumber() {
            RedactionResult result = filter.redact("Ref: 0123456789");

            assertThat(result.hasRedactions()).isFalse();
        }
    }

    @Nested
    @DisplayName("IBAN")
    class Iban {

        @Test
        @DisplayName("should redact compact IBAN")
        void shouldRedactCompact() {
            RedactionResult result = filter.redact("IBAN: GB82WEST12345698765432");

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).isEqualTo("IBAN: [IBAN:redacted]");
        }

        @Test
        @DisplayName("should redact space-separated paper format IBAN")
        void shouldRedactPaperFormat() {
            RedactionResult result = filter.redact("IBAN GB82 WEST 1234 5698 7654 32 end");

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).isEqualTo("IBAN [IBAN:redacted] end");
        }

        @Test
        @DisplayName("should redact lower-case IBAN")
        void shouldRedactLowerCase() {
            RedactionResult result = filter.redact("IBAN: gb82west12345698765432");

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).isEqualTo("IBAN: [IBAN:redacted]");
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "DE89 3704 0044 0532 0130 00", "BE68 5390 0754 7034", "gB82 WeSt 1234 5698 7654 32",
            "AT70 4111 1111 1111 1111" // The account digits also pass Luhn.
        })
        void shouldRedactOnlyTheIban(String iban) {
            RedactionResult result = filter.redact("Pay (" + iban + "), please.");

            assertThat(result.redactedContent()).isEqualTo("Pay ([IBAN:redacted]), please.");
            assertThat(result.redactedFields()).extracting(RedactionResult.RedactedField::path).containsExactly("iban");
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "GB82 WEST 1234 5698 7654 33", // Wrong checksum.
            "ab12 test case here",         // Ordinary words with an IBAN-like shape.
            "GB88WEST1234569876543",       // Passes MOD 97 but is too short for GB.
            "GB00WEST12345698000026",      // Check digits 00 are invalid.
            "BE68539007547034X"            // A longer identifier with a valid prefix.
        })
        void shouldIgnoreInvalidCandidates(String text) {
            RedactionResult result = filter.redact(text);

            assertThat(result.redactedContent()).isEqualTo(text);
            assertThat(result.redactedFields()).isEmpty();
        }

        @Test
        void shouldKeepTrailingWord() {
            assertThat(filter.redact("BE68 5390 0754 7034 then").redactedContent()).isEqualTo("[IBAN:redacted] then");
        }

        @Test
        void shouldKeepTrailingWordsAndFindTheNextIban() {
            RedactionResult result = filter.redact("BE68 5390 0754 7034 then send  GB82 WEST 1234 5698 7654 33, DE89370400440532013000.");

            assertThat(result.redactedContent()).isEqualTo("[IBAN:redacted] then send  GB82 WEST 1234 5698 7654 33, [IBAN:redacted].");
            assertThat(result.redactionCount()).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("Date of Birth")
    class DateOfBirth {

        @Test
        @DisplayName("should redact DOB in DD/MM/YYYY format")
        void shouldRedactDobDdMmYyyy() {
            String content = "DOB: 15/03/1985";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).contains("[DOB:**/**/****]");
        }

        @Test
        @DisplayName("should redact DOB with dashes")
        void shouldRedactDobWithDashes() {
            String content = "Born: 15-03-1985";

            RedactionResult result = filter.redact(content);

            assertThat(result.hasRedactions()).isTrue();
        }
    }

    @Test
    @DisplayName("should return unchanged for null content")
    void shouldHandleNullContent() {
        RedactionResult result = filter.redact(null);

        assertThat(result.hasRedactions()).isFalse();
    }

    @Test
    @DisplayName("should return unchanged for empty content")
    void shouldHandleEmptyContent() {
        RedactionResult result = filter.redact("");

        assertThat(result.hasRedactions()).isFalse();
    }

    @Test
    @DisplayName("should return unchanged for content without PII")
    void shouldHandleNoPii() {
        String content = "This is a normal message with no sensitive data.";

        RedactionResult result = filter.redact(content);

        assertThat(result.hasRedactions()).isFalse();
        assertThat(result.redactedContent()).isEqualTo(content);
    }

    @Nested
    @DisplayName("BIC and UK account number false positives")
    class BicAndAccountFalsePositives {

        @Test
        @DisplayName("should not redact ordinary capitalised words as BICs")
        void shouldNotRedactOrdinaryWordsAsBics() {
            for (String content : new String[] {
                    "PLEASE CONFIRM THE TRANSFER",
                    "Status: APPROVED, see RECEIPT 7"
            }) {
                RedactionResult result = filter.redact(content);

                assertThat(result.redactedContent()).isEqualTo(content);
                assertThat(result.hasRedactions()).isFalse();
            }
        }

        @Test
        @DisplayName("should not redact compact dates as UK account numbers")
        void shouldNotRedactCompactDates() {
            String content = "Report date 20261214, settled";

            RedactionResult result = filter.redact(content);

            assertThat(result.redactedContent()).isEqualTo(content);
            assertThat(result.hasRedactions()).isFalse();
        }

        @Test
        @DisplayName("should still redact a real-shaped BIC and account number")
        void shouldRedactRealBicAndAccountNumber() {
            String content = "Pay to BARCGB22, account 31926819";

            RedactionResult result = filter.redact(content);

            assertThat(result.redactedContent()).isEqualTo("Pay to [BIC:redacted], account [ACCT:********]");
            assertThat(result.redactedFields())
                    .extracting(RedactionResult.RedactedField::path)
                    .containsExactlyInAnyOrder("bic-swift", "uk-account-number");
        }

        @Test
        @DisplayName("BIC country code check keeps a documented false-positive limit")
        void bicCountryCodeCheckHasKnownLimit() {
            // A word whose 5th and 6th letters form a country code (e.g. CUSTOMER -> OM,
            // DOCUMENT -> ME, DEUTSCHLAND -> SC) is still masked; this limitation is
            // documented on Bic.
            assertThat(filter.redact("Check CUSTOMER").redactedContent())
                    .isEqualTo("Check [BIC:redacted]");
            assertThat(filter.redact("Status: APPROVED, see DOCUMENT 7").redactedContent())
                    .isEqualTo("Status: APPROVED, see [BIC:redacted] 7");
            assertThat(filter.redact("Country: DEUTSCHLAND").redactedContent())
                    .isEqualTo("Country: [BIC:redacted]");
        }
    }

    @Nested
    @DisplayName("Shared catalogue rules")
    class SharedCatalogue {

        @Test
        @DisplayName("NINO follows strict HMRC rules and is case-insensitive")
        void ninoFollowsStrictHmrcRules() {
            assertThat(filter.redact("AB 12 34 56 C").redactedContent()).isEqualTo("[NINO:redacted]");
            assertThat(filter.redact("ab123456c").redactedContent()).isEqualTo("[NINO:redacted]");
            assertThat(filter.redact("GB123456A").hasRedactions()).isFalse();
            assertThat(filter.redact("AB 12 3456 C").hasRedactions()).isFalse();
        }

        @Test
        @DisplayName("sort code accepts consistent single-space separators")
        void sortCodeAcceptsSpaces() {
            assertThat(filter.redact("Sort code: 12 34 56").redactedContent())
                    .isEqualTo("Sort code: [SORT:**-**-**]");
        }
    }

    @Test
    @DisplayName("should include metadata about patterns checked")
    void shouldIncludeMetadata() {
        String content = "Sort code: 12-34-56";

        RedactionResult result = filter.redact(content);

        assertThat(result.metadata()).containsKey("patternsChecked");
        assertThat(result.metadata()).containsKey("originalLength");
        assertThat(result.metadata()).containsKey("redactedLength");
    }

    @Test
    void laterRulesSeeEarlierReplacementsEvenAcrossRejectedMatches() {
        var custom = new PiiPatternFilter(List.of(
                new PiiPatternFilter.PiiPattern("first", "test", Pattern.compile("one"), "$1\\two"),
                new PiiPatternFilter.PiiPattern("reject", "test", Pattern.compile("two"), "unused", value -> false),
                new PiiPatternFilter.PiiPattern("last", "test", Pattern.compile("two"), "three")));

        var result = custom.redact("one one");

        assertThat(result.redactedContent()).isEqualTo("$1\\three $1\\three");
        assertThat(result.redactedFields()).extracting(RedactionResult.RedactedField::path)
                .containsExactly("first", "first", "last", "last");
        assertThat(result.metadata()).containsEntry("patternsChecked", 3)
                .containsEntry("originalLength", 7).containsEntry("redactedLength", 17);
    }

    @Test
    void emptyReplacementStillRemovesTheEntireInput() {
        var custom = new PiiPatternFilter(List.of(
                new PiiPatternFilter.PiiPattern("remove", "test", Pattern.compile("abc"), "")));

        assertThat(custom.redact("abc").redactedContent()).isEmpty();
    }
}
