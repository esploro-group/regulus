package group.esploro.regulus.grc.delivery;

import java.time.Duration;
import java.util.Objects;

/**
 * Retry schedule for evidence delivery: exponential backoff with a cap.
 *
 * @param maxAttempts    total attempts before an entry is dead-lettered (at least 1)
 * @param initialBackoff wait before the second attempt
 * @param maxBackoff     upper bound on any single wait
 * @param multiplier     growth factor per attempt (at least 1.0)
 */
public record RetryPolicy(int maxAttempts, Duration initialBackoff, Duration maxBackoff, double multiplier) {

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        Objects.requireNonNull(initialBackoff, "initialBackoff");
        Objects.requireNonNull(maxBackoff, "maxBackoff");
        if (initialBackoff.isNegative() || maxBackoff.isNegative() || !(multiplier >= 1.0)) {
            throw new IllegalArgumentException("backoff must be non-negative and multiplier at least 1.0");
        }
        if (initialBackoff.compareTo(maxBackoff) > 0) {
            throw new IllegalArgumentException("initialBackoff must not exceed maxBackoff");
        }
    }

    /** Five attempts, 1s doubling to a 5-minute cap. */
    public static RetryPolicy defaults() {
        return new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofMinutes(5), 2.0);
    }

    /**
     * Wait after failed attempt number {@code attempt} (1-based):
     * {@code initialBackoff * multiplier^(attempt - 1)}, capped at {@link #maxBackoff}.
     */
    public Duration backoffFor(int attempt) {
        double grown = initialBackoff.toMillis() * Math.pow(multiplier, Math.max(0, attempt - 1));
        long cap = maxBackoff.toMillis();
        return Duration.ofMillis(grown >= cap ? cap : (long) grown);
    }
}
