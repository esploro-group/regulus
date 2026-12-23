package group.esploro.regulus.compliance;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventCompactionPolicyTest {

    @Test
    void rejectsNullDurations() {
        assertThatThrownBy(() -> new EventCompactionPolicy(null, Duration.ofDays(365), true))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("fullEventRetention");
        assertThatThrownBy(() -> new EventCompactionPolicy(Duration.ofDays(90), null, true))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("summaryRetention");
    }

    @Test
    void rejectsNegativeDurations() {
        assertThatThrownBy(() -> new EventCompactionPolicy(
                Duration.ofDays(-1), Duration.ofDays(365), true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fullEventRetention");
        assertThatThrownBy(() -> new EventCompactionPolicy(
                Duration.ofDays(90), Duration.ofDays(-1), true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("summaryRetention");
    }

    @Test
    void rejectsSummaryShorterThanFull() {
        assertThatThrownBy(() -> new EventCompactionPolicy(
                Duration.ofDays(365), Duration.ofDays(30), true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("summaryRetention")
                .hasMessageContaining("fullEventRetention");
    }

    @Test
    void acceptsEqualDurations() {
        EventCompactionPolicy policy = new EventCompactionPolicy(
                Duration.ofDays(90), Duration.ofDays(90), false);

        assertThat(policy.fullEventRetention()).isEqualTo(Duration.ofDays(90));
        assertThat(policy.summaryRetention()).isEqualTo(Duration.ofDays(90));
        assertThat(policy.erasureSupported()).isFalse();
    }

    @Test
    void acceptsUnconstrained() {
        EventCompactionPolicy policy = EventCompactionPolicy.unconstrained();

        assertThat(policy.fullEventRetention()).isEqualTo(Duration.ofDays(90));
        assertThat(policy.summaryRetention()).isEqualTo(Duration.ofDays(365));
        assertThat(policy.erasureSupported()).isTrue();
    }
}
