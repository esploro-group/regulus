package group.esploro.regulus.policy.guard;

import group.esploro.regulus.policy.model.PolicyContext;
import group.esploro.regulus.policy.model.PolicyResult;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compiles and runs the business-hours example from
 * {@code documentation/docs/advanced/custom-policy-guards.md}. When the guard changes here, change the page too.
 */
@DisplayName("Custom policy guards docs page")
class CustomPolicyGuardDocExamplesTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    private final PolicyContext context = PolicyContext.builder().correlationId("test-1").build();

    @ParameterizedTest(name = "{0} London time is allowed: {1}")
    @CsvSource({
        "2026-01-15T07:59:59, false",
        "2026-01-15T08:00:00, true",
        "2026-01-15T12:00:00, true",
        "2026-01-15T17:59:59, true",
        "2026-01-15T18:00:00, false",
        "2026-01-15T22:00:00, false",
        // British Summer Time: 08:30 in London is 07:30 UTC
        "2026-07-15T08:30:00, true",
        "2026-07-15T18:30:00, false"
    })
    @DisplayName("The business-hours guard answers the same directly and through the enforcer")
    void businessHoursGuard(LocalDateTime londonTime, boolean allowed) {
        PolicyGuard guard = guardAt(londonTime);

        assertResult(guard.evaluate(context), allowed);
        assertResult(new PolicyEnforcer(List.of(guard)).enforce(context, "business-hours"), allowed);
    }

    private static void assertResult(PolicyResult result, boolean allowed) {
        assertThat(result.isAllowed()).isEqualTo(allowed);
        if (allowed) {
            assertThat(result.getViolations()).isEmpty();
        } else {
            assertThat(result.getViolations()).singleElement().satisfies(violation -> {
                assertThat(violation.policyName()).isEqualTo("business-hours");
                assertThat(violation.violationType()).isEqualTo("OUTSIDE_BUSINESS_HOURS");
                assertThat(violation.correlationId()).isEqualTo("test-1");
            });
        }
    }

    private static BusinessHoursGuard guardAt(LocalDateTime londonTime) {
        return new BusinessHoursGuard(Clock.fixed(londonTime.atZone(LONDON).toInstant(), LONDON));
    }

    // Copied from the page, without @Component.
    static class BusinessHoursGuard implements PolicyGuard {

        private static final ZoneId UK_ZONE = ZoneId.of("Europe/London");
        private static final LocalTime OPEN = LocalTime.of(8, 0);
        private static final LocalTime CLOSE = LocalTime.of(18, 0);

        private final Clock clock;

        public BusinessHoursGuard(Clock clock) {
            this.clock = clock;
        }

        @Override
        public String getName() {
            return "business-hours";
        }

        @Override
        public PolicyResult evaluate(PolicyContext context) {
            LocalTime now = LocalTime.now(clock.withZone(UK_ZONE));

            if (now.isBefore(OPEN) || !now.isBefore(CLOSE)) {
                return PolicyResult.deny(PolicyViolation.builder()
                    .policyName(getName())
                    .violationType("OUTSIDE_BUSINESS_HOURS")
                    .message("Service available 08:00 to 18:00 UK time only")
                    .severity(PolicyViolation.Severity.MEDIUM)
                    .correlationId(context.getCorrelationId().orElse(null))
                    .build());
            }

            return PolicyResult.allow();
        }
    }
}
