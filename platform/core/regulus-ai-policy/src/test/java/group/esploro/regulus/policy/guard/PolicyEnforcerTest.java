package group.esploro.regulus.policy.guard;

import group.esploro.regulus.policy.model.PolicyContext;
import group.esploro.regulus.policy.model.PolicyResult;
import group.esploro.regulus.policy.model.PolicyViolation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@DisplayName("Policy Enforcer")
class PolicyEnforcerTest {

    private PolicyEnforcer enforcer;
    private LeiPolicyGuard leiGuard;
    private PurposeCodePolicyGuard purposeCodeGuard;
    private ConsentPolicyGuard consentGuard;

    @BeforeEach
    void setUp() {
        leiGuard = new LeiPolicyGuard();
        purposeCodeGuard = new PurposeCodePolicyGuard();
        consentGuard = new ConsentPolicyGuard();
        enforcer = new PolicyEnforcer(List.of(leiGuard, purposeCodeGuard, consentGuard));
    }

    @Test
    @DisplayName("should list all registered policies")
    void shouldListRegisteredPolicies() {
        List<String> policies = enforcer.getRegisteredPolicies();

        assertThat(policies).containsExactlyInAnyOrder(
            "require.LEI",
            "require.PurposeCode",
            "require.Consent"
        );
    }

    @Nested
    @DisplayName("enforce all policies")
    class EnforceAll {

        @Test
        @DisplayName("should pass when all policies satisfied")
        void shouldPassWhenAllSatisfied() {
            PolicyContext context = PolicyContext.builder()
                .legalEntityIdentifier("MLU0ZO3ML4LN2LL2TL39")
                .purposeCode("CONTRACT_PERFORMANCE")
                .lawfulBasis("CONTRACT")
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAll(context);

            assertThat(result.isAllowed()).isTrue();
        }

        @Test
        @DisplayName("should fail when LEI missing")
        void shouldFailWhenLeiMissing() {
            PolicyContext context = PolicyContext.builder()
                .purposeCode("CONTRACT_PERFORMANCE")
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAll(context);

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations()).anyMatch(v -> v.policyName().equals("require.LEI"));
        }

        @Test
        @DisplayName("should collect multiple violations")
        void shouldCollectMultipleViolations() {
            PolicyContext context = PolicyContext.builder()
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAll(context);

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations()).hasSizeGreaterThanOrEqualTo(2);
        }
    }

    @Nested
    @DisplayName("enforce specific policies")
    class EnforceSpecific {

        @Test
        @DisplayName("should only enforce specified policies")
        void shouldOnlyEnforceSpecified() {
            PolicyContext context = PolicyContext.builder()
                .legalEntityIdentifier("MLU0ZO3ML4LN2LL2TL39")
                // Missing purpose code
                .correlationId("test-123")
                .build();

            // Only enforce LEI
            PolicyResult result = enforcer.enforce(context, "require.LEI");

            assertThat(result.isAllowed()).isTrue();
        }

        @Test
        @DisplayName("should report unknown policies")
        void shouldReportUnknownPolicies() {
            PolicyContext context = PolicyContext.builder()
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforce(context, "unknown.policy");

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations().get(0).violationType()).isEqualTo("UNKNOWN_POLICY");
        }
    }

    @Nested
    @DisplayName("enforce any policy (OR mode)")
    class EnforceAny {

        @Test
        @DisplayName("should pass if any policy passes")
        void shouldPassIfAnyPasses() {
            PolicyContext context = PolicyContext.builder()
                .legalEntityIdentifier("MLU0ZO3ML4LN2LL2TL39")
                // Missing purpose code - but LEI passes
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAny(context, "require.LEI", "require.PurposeCode");

            assertThat(result.isAllowed()).isTrue();
        }

        @Test
        @DisplayName("should fail if no policy passes")
        void shouldFailIfNonePasses() {
            PolicyContext context = PolicyContext.builder()
                // Missing both LEI and purpose code
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAny(context, "require.LEI", "require.PurposeCode");

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations()).hasSizeGreaterThanOrEqualTo(2);
        }

        @Test
        @DisplayName("should report every unknown policy when all names are unknown")
        void shouldReportAllUnknownPolicies() {
            PolicyContext context = PolicyContext.builder().correlationId("test-123").build();

            PolicyResult result = enforcer.enforceAny(context, "require.Lei", "require.Nothing");

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations())
                .extracting(PolicyViolation::policyName, PolicyViolation::violationType)
                .containsExactly(
                    tuple("require.Lei", "UNKNOWN_POLICY"),
                    tuple("require.Nothing", "UNKNOWN_POLICY"));
        }

        @Test
        @DisplayName("should pass if a known policy passes next to an unknown one")
        void shouldPassNextToUnknownPolicy() {
            PolicyContext context = PolicyContext.builder()
                .legalEntityIdentifier("MLU0ZO3ML4LN2LL2TL39")
                .correlationId("test-123")
                .build();

            PolicyResult result = enforcer.enforceAny(context, "require.Nothing", "require.LEI");

            assertThat(result.isAllowed()).isTrue();
        }

        @Test
        @DisplayName("should report the unknown policy next to the guard's own violation")
        void shouldReportUnknownNextToDenied() {
            PolicyContext context = PolicyContext.builder().correlationId("test-123").build();

            PolicyResult result = enforcer.enforceAny(context, "require.Nothing", "require.LEI");

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations())
                .extracting(PolicyViolation::policyName)
                .contains("require.Nothing", "require.LEI");
        }

        @Test
        @DisplayName("should give a reason when no policy names are given")
        void shouldGiveReasonWithoutPolicyNames() {
            PolicyContext context = PolicyContext.builder().correlationId("test-123").build();

            PolicyResult result = enforcer.enforceAny(context);

            assertThat(result.isDenied()).isTrue();
            assertThat(result.getViolations())
                .extracting(PolicyViolation::violationType)
                .containsExactly("NO_POLICIES");
        }
    }
}
