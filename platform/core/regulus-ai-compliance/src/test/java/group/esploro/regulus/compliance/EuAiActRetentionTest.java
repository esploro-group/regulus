package group.esploro.regulus.compliance;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI Act record-keeping minimum. Regulation (EU) 2024/1689 Art. 19(1) requires providers to keep
 * logs "of at least six months"; Art. 26(6) uses the same wording for deployers. Six calendar
 * months span 181 to 184 days, so the longest such span (184 days) is the safe minimum.
 */
class EuAiActRetentionTest {

    @Test
    void rawEventRetentionCoversSixCalendarMonths() {
        Duration raw = ComplianceProfiles.byId("eu-ai-act").retention().fullEventRetention();

        assertThat(raw)
                .as("Art. 19(1) and Art. 26(6) of Regulation (EU) 2024/1689: logs kept at least six months")
                .isGreaterThanOrEqualTo(Duration.ofDays(184));
    }
}
