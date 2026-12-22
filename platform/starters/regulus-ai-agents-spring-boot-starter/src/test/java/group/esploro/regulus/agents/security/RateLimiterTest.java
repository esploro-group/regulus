package group.esploro.regulus.agents.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimiterTest {

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveRequestsPerSecond(int rate) {
        assertThatThrownBy(() -> new RateLimiter(rate, 2))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("requestsPerSecond");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveBurstCapacity(int capacity) {
        assertThatThrownBy(() -> new RateLimiter(1, capacity))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("burstCapacity");
    }

    @Test
    void consumesBurstPerClientAndBlocksFurtherRequests() {
        RateLimiter limiter = new RateLimiter(1, 2);

        assertThat(limiter.allowRequest("client-a")).isTrue();
        assertThat(limiter.allowRequest("client-a")).isTrue();
        assertThat(limiter.allowRequest("client-a")).isFalse();
        assertThat(limiter.allowRequest("client-b")).isTrue();
    }

    @Test
    void reportsRemainingTokensAndResetTime() {
        RateLimiter limiter = new RateLimiter(1, 2);

        assertThat(limiter.getRemainingTokens("unknown-client")).isEqualTo(2);

        limiter.allowRequest("client-a");
        limiter.allowRequest("client-a");
        assertThat(limiter.allowRequest("client-a")).isFalse();

        Instant resetTime = limiter.getResetTime("client-a");
        assertThat(resetTime).isNotNull().isAfterOrEqualTo(Instant.now());
    }
}
