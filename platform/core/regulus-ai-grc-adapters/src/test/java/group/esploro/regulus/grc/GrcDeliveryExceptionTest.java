package group.esploro.regulus.grc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;

class GrcDeliveryExceptionTest {

    @Nested
    @DisplayName("verdict")
    class Verdict {

        @ParameterizedTest(name = "status {0} is {1}")
        @CsvSource({
                "0,     RETRYABLE",
                "429,   RETRYABLE",
                "500,   RETRYABLE",
                "503,   RETRYABLE",
                "400,   PERMANENT",
                "401,   PERMANENT",
                "403,   PERMANENT",
                "404,   PERMANENT",
                "422,   PERMANENT"
        })
        void classifiesStatus(int status, String expected) {
            GrcDeliveryException failure = GrcDeliveryException.fromResponse("Vendor", status, null, "");

            assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.valueOf(expected));
            assertThat(failure.isRetryable()).isEqualTo(expected.equals("RETRYABLE"));
            assertThat(failure.getStatusCode()).isEqualTo(status);
        }

        @Test
        void transportFailureIsRetryableWithStatusZero() {
            GrcDeliveryException failure = GrcDeliveryException.transportFailure("Vendor", new java.io.IOException("refused"));

            assertThat(failure.getStatusCode()).isZero();
            assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.RETRYABLE);
            assertThat(failure.getMessage()).isEqualTo("Vendor delivery failed: refused");
            assertThat(failure.getCause()).hasMessage("refused");
        }

        @Test
        void transportFailureWithoutMessageUsesTheCauseClass() {
            GrcDeliveryException failure = GrcDeliveryException.transportFailure("Vendor", new java.io.IOException());

            assertThat(failure.getMessage()).isEqualTo("Vendor delivery failed: IOException");
        }
    }

    @Nested
    @DisplayName("Retry-After")
    class RetryAfter {

        @ParameterizedTest
        @ValueSource(strings = {"120", " 120 ", "0120"})
        void parsesDelaySeconds(String header) {
            assertThat(GrcDeliveryException.parseRetryAfter(header)).contains(Duration.ofSeconds(120));
        }

        @Test
        void parsesZeroSeconds() {
            assertThat(GrcDeliveryException.parseRetryAfter("0")).contains(Duration.ZERO);
        }

        @Test
        void parsesAnHttpDate() {
            String inTwoMinutes = DateTimeFormatter.RFC_1123_DATE_TIME
                    .format(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(2));

            Duration parsed = GrcDeliveryException.parseRetryAfter(inTwoMinutes).orElseThrow();

            assertThat(parsed).isBetween(Duration.ofSeconds(110), Duration.ofSeconds(125));
        }

        @Test
        void anHttpDateInThePastYieldsZero() {
            String lastYear = DateTimeFormatter.RFC_1123_DATE_TIME
                    .format(ZonedDateTime.now(ZoneOffset.UTC).minusYears(1));

            assertThat(GrcDeliveryException.parseRetryAfter(lastYear)).contains(Duration.ZERO);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   ", "soon", "-5", "99999999999999999999999999"})
        void emptyForMalformedOrNegativeValues(String header) {
            assertThat(GrcDeliveryException.parseRetryAfter(header)).isEmpty();
        }

        @Test
        void emptyForNull() {
            assertThat(GrcDeliveryException.parseRetryAfter(null)).isEmpty();
        }

        @Test
        void fromResponseCarriesTheParsedHint() {
            GrcDeliveryException failure = GrcDeliveryException.fromResponse("Vendor", 429, "120", "slow down");

            assertThat(failure.getRetryAfter()).isEqualTo(Duration.ofSeconds(120));
        }
    }

    @Nested
    @DisplayName("message")
    class Message {

        @Test
        void collapsesWhitespaceAndClampsALongBody() {
            String body = "x".repeat(1000) + "\n\t" + "y".repeat(1000);

            GrcDeliveryException failure = GrcDeliveryException.fromResponse("Vendor", 503, null, body);

            assertThat(failure.getMessage())
                    .startsWith("Vendor returned 503: x")
                    .doesNotContain("\n", "\t");
            assertThat(failure.getMessage().length()).isLessThanOrEqualTo("Vendor returned 503: ".length() + 256 + 1);
        }

        @Test
        void emptyBodyLeavesJustTheStatus() {
            assertThat(GrcDeliveryException.fromResponse("Vendor", 502, null, "  ").getMessage())
                    .isEqualTo("Vendor returned 502");
            assertThat(GrcDeliveryException.fromResponse("Vendor", 502, null, null).getMessage())
                    .isEqualTo("Vendor returned 502");
        }
    }
}
