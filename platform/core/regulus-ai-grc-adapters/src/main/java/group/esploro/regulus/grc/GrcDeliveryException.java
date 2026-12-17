package group.esploro.regulus.grc;

import lombok.Getter;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.function.IntPredicate;

/**
 * A failed evidence delivery, carrying what the retry layer needs: the HTTP status (or {@code 0}
 * for a transport failure), the vendor's {@code Retry-After} hint when present, and whether
 * another attempt could succeed.
 *
 * <p>Adapters throw this instead of an {@code IllegalStateException} so
 * {@link group.esploro.regulus.grc.delivery.ReliableEvidenceDelivery} can tell a transient outage
 * (429, 5xx, connection refused) from a permanent rejection (401, 403, 400) and dead-letter the
 * latter immediately instead of retrying it until the cap.
 */
@Getter
public final class GrcDeliveryException extends RuntimeException {

    /** How the retry layer should treat the failure. */
    public enum Verdict {
        RETRYABLE,
        PERMANENT
    }

    /** Response bodies are kept short: they end up in logs, dead-letter files and audit events. */
    private static final int MAX_BODY = 256;

    private static final IntPredicate TRANSIENT_STATUS =
            status -> status == 0 || status == 429 || status >= 500;

    private final int statusCode;
    private final Duration retryAfter;

    public GrcDeliveryException(String message, int statusCode, Duration retryAfter, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.retryAfter = retryAfter;
    }

    /** Whether this failure should be retried: transport errors, 429 and 5xx yes; other 4xx no. */
    public Verdict verdict() {
        return TRANSIENT_STATUS.test(statusCode) ? Verdict.RETRYABLE : Verdict.PERMANENT;
    }

    public boolean isRetryable() {
        return verdict() == Verdict.RETRYABLE;
    }

    /** Builds the exception for a non-2xx response, parsing and clamping the body. */
    public static GrcDeliveryException fromResponse(String vendor, int statusCode,
                                                    String retryAfterHeader, String body) {
        return new GrcDeliveryException(
                vendor + " returned " + statusCode + summarise(body),
                statusCode, parseRetryAfter(retryAfterHeader).orElse(null), null);
    }

    /** Builds the exception for a connection failure, timeout or interrupted call. */
    public static GrcDeliveryException transportFailure(String vendor, Throwable cause) {
        String detail = Optional.ofNullable(cause.getMessage())
                .orElseGet(() -> cause.getClass().getSimpleName());
        return new GrcDeliveryException(vendor + " delivery failed: " + detail, 0, null, cause);
    }

    /**
     * Parses a {@code Retry-After} header: either delay-seconds or an HTTP-date. Empty when the
     * header is absent or malformed, so the caller falls back to its own backoff.
     */
    static Optional<Duration> parseRetryAfter(String header) {
        return Optional.ofNullable(header).map(String::trim)
                .flatMap(GrcDeliveryException::asDelaySeconds)
                .or(() -> Optional.ofNullable(header).map(String::trim).flatMap(GrcDeliveryException::asHttpDate));
    }

    private static Optional<Duration> asDelaySeconds(String value) {
        // at most 18 digits: anything longer would overflow a long before reaching Duration
        boolean digits = !value.isEmpty() && value.length() <= 18 && value.chars().allMatch(Character::isDigit);
        return Optional.of(value).filter(ignored -> digits).map(Long::parseLong).map(Duration::ofSeconds);
    }

    private static Optional<Duration> asHttpDate(String value) {
        try {
            ZonedDateTime when = ZonedDateTime.parse(value,
                    DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ROOT));
            Duration delay = Duration.between(ZonedDateTime.now(when.getZone()), when);
            return Optional.of(delay.isNegative() ? Duration.ZERO : delay);
        } catch (DateTimeParseException notADate) {
            return Optional.empty();
        }
    }

    private static String summarise(String body) {
        return Optional.ofNullable(body)
                .map(b -> b.replaceAll("\\s+", " ").trim())
                .filter(b -> !b.isEmpty())
                .map(b -> ": " + (b.length() <= MAX_BODY ? b : b.substring(0, MAX_BODY) + "…"))
                .orElse("");
    }
}
