package group.esploro.regulus.llm.resilience;

import io.github.resilience4j.retry.RetryConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResilientLlmClientRetryTest {
    @Test
    void shouldApplyExponentialBackoff() {

        // Arrange
        ResilienceConfig config = ResilienceConfig.builder()
                .retryWaitDurationMs(1000)
                .retryExponentialMultiplier(2.0)
                .build();

        // Act
        RetryConfig retryConfig = ResilientLlmClient.retryConfig(config);

        // Assert
        assertThat(retryConfig.getIntervalBiFunction().apply(1, null))
                .isEqualTo(1000L);

        assertThat(retryConfig.getIntervalBiFunction().apply(2, null))
                .isEqualTo(2000L);

        assertThat(retryConfig.getIntervalBiFunction().apply(3, null))
                .isEqualTo(4000L);
    }

    @Test
    void shouldKeepFixedDelayWhenMultiplierIsOne() {

        // Arrange
        ResilienceConfig config = ResilienceConfig.builder()
                .retryWaitDurationMs(1000)
                .retryExponentialMultiplier(1.0)
                .build();

        // Act
        RetryConfig retryConfig = ResilientLlmClient.retryConfig(config);

        // Assert
        assertThat(retryConfig.getIntervalBiFunction().apply(1, null))
                .isEqualTo(1000L);

        assertThat(retryConfig.getIntervalBiFunction().apply(2, null))
                .isEqualTo(1000L);

        assertThat(retryConfig.getIntervalBiFunction().apply(3, null))
                .isEqualTo(1000L);
    }

}