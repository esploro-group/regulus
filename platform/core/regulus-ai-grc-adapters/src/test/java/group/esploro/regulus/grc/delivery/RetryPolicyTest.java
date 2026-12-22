package group.esploro.regulus.grc.delivery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class RetryPolicyTest {

    @Test
    void defaultsHaveDoublingBackoffCappedAtFiveMinutes() {
        RetryPolicy policy = RetryPolicy.defaults();

        assertThat(policy.maxAttempts()).isEqualTo(5);
        assertThat(policy.backoffFor(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.backoffFor(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.backoffFor(3)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.backoffFor(10)).isEqualTo(Duration.ofMinutes(5));
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, 0.0, 0.5, 0.999999})
    void rejectsMultiplierBelowOneOrNaN(double multiplier) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofMinutes(5), multiplier))
                .withMessageContaining("multiplier");
    }

    @Test
    void rejectsNullInitialBackoff() {
        assertThatNullPointerException()
                .isThrownBy(() -> new RetryPolicy(5, null, Duration.ofMinutes(5), 2.0))
                .withMessageContaining("initialBackoff");
    }

    @Test
    void rejectsNullMaxBackoff() {
        assertThatNullPointerException()
                .isThrownBy(() -> new RetryPolicy(5, Duration.ofSeconds(1), null, 2.0))
                .withMessageContaining("maxBackoff");
    }

    @Test
    void rejectsNegativeBackoffs() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(5, Duration.ofSeconds(-1), Duration.ofMinutes(5), 2.0));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofSeconds(-1), 2.0));
    }

    @Test
    void rejectsInitialBackoffAboveMaxBackoff() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(5, Duration.ofMinutes(6), Duration.ofMinutes(5), 2.0))
                .withMessageContaining("initialBackoff");
    }

    @Test
    void rejectsFewerThanOneAttempt() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RetryPolicy(0, Duration.ofSeconds(1), Duration.ofMinutes(5), 2.0))
                .withMessageContaining("maxAttempts");
    }
}
