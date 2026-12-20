package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.policy.language.PolicyInput;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.language.PolicySets;
import group.esploro.regulus.policy.model.PolicyContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the ADK-facing decider over policy-language rules and the PolicyContext mapping. */
class PolicyDeciderPolicySetTest {

    private static final PolicySet POLICY = PolicySets.parse("""
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: acme-policy
              version: "2026.12.1"
            spec:
              rules:
                - id: uk-credit-only
                  clause: "UK GDPR Art. 5(1)(b)"
                  when:
                    tenant: acme-uk
                    jurisdiction: UK
                    purpose: CREDIT_DECISION
                    target:
                      kind: tool
                      id: credit_decision
                    claims:
                      roles: credit-officer
                  then:
                    effect: block
                    code: outside_credit_policy
                    reason: Credit decisions are restricted to UK credit officers.
                - id: confirm-service-callers
                  clause: "internal segregation of duties"
                  when:
                    claims:
                      principal_type: SERVICE
                  then:
                    effect: require_confirmation
                    code: service_confirmation
                    reason: Service callers need human confirmation.
                - id: extension-claim
                  clause: "internal policy"
                  when:
                    claims:
                      department: risk
                  then:
                    effect: allow
                    code: risk_department
                    reason: The risk department is allowed.
                - id: missing-purpose
                  clause: "GDPR Art. 5(1)(b)"
                  when:
                    purpose:
                      absent: true
                  then:
                    effect: block
                    code: missing_purpose
                    reason: Purpose code is required.
            """);

    @Test
    void mapsIdentityClaimsTenantJurisdictionTargetAndAttributes() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CREDIT_DECISION")
                .userId("u-1")
                .attribute(PolicyDecider.TARGET_KIND, "tool")
                .attribute(PolicyDecider.TARGET_ID, "credit_decision")
                .attribute("regulus.tenant", "acme-uk")
                .attribute("regulus.jurisdiction", "UK")
                .attribute("regulus.roles", "viewer, credit-officer")
                .attribute("regulus.principal_type", "HUMAN")
                .attribute("regulus.claims.department", "ops")
                .attribute("channel", "branch")
                .build();

        PolicyDecision decision = PolicyDecider.fromPolicySet(POLICY).decide(context);

        assertThat(decision).isInstanceOf(PolicyDecision.Block.class);
        PolicyDecision.Block block = (PolicyDecision.Block) decision;
        assertThat(block.code()).isEqualTo("outside_credit_policy");
        assertThat(block.clauseCitation()).isEqualTo("UK GDPR Art. 5(1)(b)");
    }

    @Test
    void requireConfirmationCarriesTheCitedClause() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CREDIT_DECISION")
                .attribute(PolicyDecider.TARGET_KIND, "model")
                .attribute(PolicyDecider.TARGET_ID, "gemini-2.5-pro")
                .attribute("regulus.principal_type", "SERVICE")
                .build();

        PolicyDecision decision = PolicyDecider.fromPolicySet(POLICY).decide(context);

        assertThat(decision).isInstanceOf(PolicyDecision.RequireConfirmation.class);
        PolicyDecision.RequireConfirmation confirmation = (PolicyDecision.RequireConfirmation) decision;
        assertThat(confirmation.code()).isEqualTo("service_confirmation");
        assertThat(confirmation.clauseCitation()).isEqualTo("internal segregation of duties");
    }

    @Test
    void claimExtensionsAreMatchedWithoutTheReservedPrefix() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CUSTOMER_SUPPORT")
                .attribute(PolicyDecider.TARGET_KIND, "tool")
                .attribute(PolicyDecider.TARGET_ID, "lookup_rates")
                .attribute("regulus.claims.department", "risk")
                .build();

        PolicyDecision decision = PolicyDecider.fromPolicySet(POLICY).decide(context);

        assertThat(decision).isInstanceOf(PolicyDecision.Allow.class);
    }

    @Test
    void commaSeparatedClaimsAreSplitIntoValues() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CREDIT_DECISION")
                .attribute(PolicyDecider.TARGET_KIND, "tool")
                .attribute(PolicyDecider.TARGET_ID, "credit_decision")
                .attribute("regulus.tenant", "acme-uk")
                .attribute("regulus.jurisdiction", "UK")
                .attribute("regulus.roles", "viewer,credit-officer")
                .build();

        assertThat(PolicyDecider.fromPolicySet(POLICY).decide(context))
                .isInstanceOf(PolicyDecision.Block.class);
    }

    @Test
    void blankPurposeIsTreatedAsMissing() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("  ")
                .attribute(PolicyDecider.TARGET_KIND, "model")
                .attribute(PolicyDecider.TARGET_ID, "gemini-2.5-flash")
                .build();

        PolicyDecision decision = PolicyDecider.fromPolicySet(POLICY).decide(context);

        assertThat(decision).isInstanceOf(PolicyDecision.Block.class);
        assertThat(((PolicyDecision.Block) decision).code()).isEqualTo("missing_purpose");
    }

    @Test
    void noMatchingRuleAllowsTheCall() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CUSTOMER_SUPPORT")
                .attribute(PolicyDecider.TARGET_KIND, "model")
                .attribute(PolicyDecider.TARGET_ID, "gemini-2.5-flash")
                .build();

        assertThat(PolicyDecider.fromPolicySet(POLICY).decide(context))
                .isInstanceOf(PolicyDecision.Allow.class);
    }

    @Test
    void policyInputMappingKeepsUnknownAttributesAndSkipsReservedFields() {
        PolicyContext context = PolicyContext.builder()
                .purposeCode("CREDIT_DECISION")
                .attribute(PolicyDecider.TARGET_KIND, "tool")
                .attribute(PolicyDecider.TARGET_ID, "credit_decision")
                .attribute("regulus.tenant", "acme-uk")
                .attribute("regulus.jurisdiction", "UK")
                .attribute("regulus.roles", "viewer, credit-officer")
                .attribute("regulus.claims.department", "risk,ops")
                .attribute("channel", "branch")
                .build();

        PolicyInput input = PolicyContexts.toInput(context);

        assertThat(input.tenant()).isEqualTo("acme-uk");
        assertThat(input.jurisdiction()).isEqualTo("UK");
        assertThat(input.purposeCode()).isEqualTo("CREDIT_DECISION");
        assertThat(input.targetKind()).isEqualTo("tool");
        assertThat(input.targetId()).isEqualTo("credit_decision");
        assertThat(input.claims().get("roles")).containsExactlyInAnyOrder("viewer", "credit-officer");
        assertThat(input.claims().get("department")).containsExactlyInAnyOrder("risk", "ops");
        assertThat(input.claims()).doesNotContainKeys("tenant", "jurisdiction", "target_kind", "target_id");
        assertThat(input.attributes()).containsExactly(java.util.Map.entry("channel", "branch"));
    }

    @Test
    void internalPolicyDecisionMapsOntoControlDecisionWithClause() {
        PolicyDecision confirmation = new PolicyDecision.RequireConfirmation(
                "vulnerable_customer", "Enhanced HITL required", "FG22/5 §4");

        ControlDecision decision = ControlDecision.fromPolicy(RegulusPolicyPlugin.NAME, confirmation);

        assertThat(decision.outcome()).isEqualTo(ControlDecision.Outcome.REQUIRE_CONFIRMATION);
        assertThat(decision.clause()).isEqualTo("FG22/5 §4");
        assertThat(decision.refusalMessage()).contains("[FG22/5 §4]");
        assertThat(ControlDecision.fromPolicy(RegulusPolicyPlugin.NAME, PolicyDecision.ALLOW).isAllowed()).isTrue();
    }

    // Same cases and expected strings as test_policy_attributes_match_java in
    // adapters/python/tests/test_client.py.
    private static final Map<String, Object> POLICY_ATTRIBUTE_VALUES = Map.ofEntries(
            Map.entry("str", "hello"),
            Map.entry("bool_true", true),
            Map.entry("bool_false", false),
            Map.entry("int", 42),
            Map.entry("float", 1.5),
            Map.entry("decimal", new BigDecimal("12.34")),
            Map.entry("dict", Map.of("tier", 1)),
            Map.entry("list", List.of(true, false)),
            Map.entry("list_with_none", Collections.singletonList(null)),
            Map.entry("datetime", OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, ZoneOffset.UTC)));

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvFileSource(resources = "/policy-attributes.csv", numLinesToSkip = 1)
    void policyAttributesMatchPython(String caseName, String expected) {
        Object value = POLICY_ATTRIBUTE_VALUES.get(caseName);
        PolicyContext context = PolicyContext.builder().attribute("attr", value).build();

        PolicyInput input = PolicyContexts.toInput(context);

        if (expected == null) {
            assertThat(input.attributes()).doesNotContainKey("attr");
            assertThat(RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + "attr", value))
                            .build()
                            .attributes())
                    .doesNotContainKey("attr");
        } else {
            assertThat(input.attributes()).containsExactly(Map.entry("attr", expected));
            assertThat(RegulusState.read(Map.of(RegulusState.ATTRIBUTE_PREFIX + "attr", value))
                            .build()
                            .attributes())
                    .containsExactly(Map.entry("attr", expected));
        }
    }
}
