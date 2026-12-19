package group.esploro.regulus.policy.language;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyEvaluatorTest {

    private static final PolicySet POLICY = PolicySets.parse("""
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: acme-policy
              version: "2026.12.1"
            spec:
              rules:
                - id: block-non-uk-credit
                  clause: "UK GDPR Art. 5(1)(b)"
                  when:
                    tenant: [acme-uk, acme-holding]
                    jurisdiction: UK
                    purpose: CREDIT_DECISION
                    target:
                      kind: tool
                      id: [credit_decision, credit_committee]
                  then:
                    effect: block
                    code: outside_credit_policy
                    reason: Credit decisions are restricted to UK tenants.
                - id: confirm-vulnerable
                  clause: "FCA FG22/5 §4"
                  when:
                    attributes:
                      vulnerable_customer: "true"
                  then:
                    effect: require_confirmation
                    code: vulnerable_customer
                    reason: Enhanced HITL required.
                - id: block-service-operators
                  clause: "internal segregation of duties"
                  when:
                    claims:
                      roles: [operator]
                      principal_type: SERVICE
                  then:
                    effect: block
                    code: service_operator_forbidden
                    reason: Service identities may not operate this agent.
                - id: require-purpose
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
    void matchesEveryDimensionTogetherAndCarriesRuleMetadata() {
        PolicyInput input = PolicyInput.builder()
                .tenant("acme-holding")
                .jurisdiction("UK")
                .purposeCode("CREDIT_DECISION")
                .target("tool", "credit_committee")
                .build();

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(POLICY, input);

        assertThat(evaluation.effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluation.ruleId()).isEqualTo("block-non-uk-credit");
        assertThat(evaluation.code()).isEqualTo("outside_credit_policy");
        assertThat(evaluation.reason()).isEqualTo("Credit decisions are restricted to UK tenants.");
        assertThat(evaluation.clause()).isEqualTo("UK GDPR Art. 5(1)(b)");
        assertThat(evaluation.policyId()).isEqualTo("acme-policy");
        assertThat(evaluation.policyVersion()).isEqualTo("2026.12.1");
        assertThat(evaluation.isAllowed()).isFalse();
        assertThat(evaluation.isDefaultAllow()).isFalse();
    }

    @Test
    void aSingleFailedConditionMakesTheRuleNotMatch() {
        PolicyInput wrongTenant = PolicyInput.builder()
                .tenant("acme-us")
                .jurisdiction("UK")
                .purposeCode("CREDIT_DECISION")
                .target("tool", "credit_decision")
                .build();
        PolicyInput wrongJurisdiction = PolicyInput.builder()
                .tenant("acme-uk")
                .jurisdiction("EU")
                .purposeCode("CREDIT_DECISION")
                .target("tool", "credit_decision")
                .build();
        PolicyInput wrongTargetKind = PolicyInput.builder()
                .tenant("acme-uk")
                .jurisdiction("UK")
                .purposeCode("CREDIT_DECISION")
                .target("model", "credit_decision")
                .build();
        PolicyInput wrongTargetId = PolicyInput.builder()
                .tenant("acme-uk")
                .jurisdiction("UK")
                .purposeCode("CREDIT_DECISION")
                .target("tool", "lookup_rates")
                .build();

        for (PolicyInput input : List.of(wrongTenant, wrongJurisdiction, wrongTargetKind, wrongTargetId)) {
            assertThat(PolicyEvaluator.evaluate(POLICY, input).ruleId())
                    .as("input %s", input)
                    .isNotEqualTo("block-non-uk-credit");
        }
    }

    @Test
    void firstMatchingRuleWins() {
        PolicyInput input = PolicyInput.builder()
                .tenant("acme-uk")
                .jurisdiction("UK")
                .purposeCode("CREDIT_DECISION")
                .target("tool", "credit_decision")
                .attribute("vulnerable_customer", "true")
                .build();

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(POLICY, input);

        assertThat(evaluation.effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluation.ruleId()).isEqualTo("block-non-uk-credit");
    }

    @Test
    void allowsByDefaultWhenNoRuleMatches() {
        PolicyInput input = PolicyInput.builder()
                .tenant("acme-uk")
                .jurisdiction("UK")
                .purposeCode("CUSTOMER_SUPPORT")
                .target("tool", "lookup_rates")
                .attribute("vulnerable_customer", "false")
                .build();

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(POLICY, input);

        assertThat(evaluation.effect()).isEqualTo(Effect.ALLOW);
        assertThat(evaluation.isAllowed()).isTrue();
        assertThat(evaluation.isDefaultAllow()).isTrue();
        assertThat(evaluation.ruleId()).isNull();
        assertThat(evaluation.policyId()).isEqualTo("acme-policy");
        assertThat(evaluation.policyVersion()).isEqualTo("2026.12.1");
    }

    @Test
    void attributeConditionIsAnExactMatchOnTheStringValue() {
        PolicyInput vulnerable = PolicyInput.builder()
                .purposeCode("CUSTOMER_SUPPORT")
                .attribute("vulnerable_customer", "true")
                .build();
        PolicyInput notFlagged = PolicyInput.builder()
                .purposeCode("CUSTOMER_SUPPORT")
                .attribute("vulnerable_customer", "false")
                .build();
        PolicyInput absent = PolicyInput.builder().purposeCode("CUSTOMER_SUPPORT").build();

        assertThat(PolicyEvaluator.evaluate(POLICY, vulnerable).ruleId()).isEqualTo("confirm-vulnerable");
        assertThat(PolicyEvaluator.evaluate(POLICY, notFlagged).isDefaultAllow()).isTrue();
        assertThat(PolicyEvaluator.evaluate(POLICY, absent).isDefaultAllow()).isTrue();
    }

    @Test
    void claimConditionMatchesAnyHeldValueAndNeedsAllClaims() {
        PolicyInput serviceOperator = PolicyInput.builder()
                .purposeCode("CREDIT_DECISION")
                .claim("roles", "viewer")
                .claim("roles", "operator")
                .claim("principal_type", "SERVICE")
                .build();
        PolicyInput humanOperator = PolicyInput.builder()
                .purposeCode("CREDIT_DECISION")
                .claim("roles", "operator")
                .claim("principal_type", "HUMAN")
                .build();
        PolicyInput serviceApprover = PolicyInput.builder()
                .purposeCode("CREDIT_DECISION")
                .claim("roles", "approver")
                .claim("principal_type", "SERVICE")
                .build();

        assertThat(PolicyEvaluator.evaluate(POLICY, serviceOperator).ruleId()).isEqualTo("block-service-operators");
        assertThat(PolicyEvaluator.evaluate(POLICY, humanOperator).isDefaultAllow()).isTrue();
        assertThat(PolicyEvaluator.evaluate(POLICY, serviceApprover).isDefaultAllow()).isTrue();
    }

    @Test
    void absentConditionMatchesMissingOrBlankPurpose() {
        PolicyInput missing = PolicyInput.builder().target("model", "gemini").build();
        PolicyInput blank = PolicyInput.builder().purposeCode("   ").target("model", "gemini").build();
        PolicyInput present = PolicyInput.builder().purposeCode("CREDIT_DECISION").build();

        assertThat(PolicyEvaluator.evaluate(POLICY, missing).code()).isEqualTo("missing_purpose");
        assertThat(PolicyEvaluator.evaluate(POLICY, blank).code()).isEqualTo("missing_purpose");
        assertThat(PolicyEvaluator.evaluate(POLICY, present).ruleId()).isNull();
    }

    @Test
    void absentClaimConditionMatchesAnIdentityWithoutThatClaim() {
        PolicySet policy = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: claim-presence
                  version: "1"
                spec:
                  rules:
                    - id: needs-adapter-claim
                      clause: "internal policy"
                      when:
                        claims:
                          identity.adapter:
                            absent: true
                      then:
                        effect: block
                        code: no_adapter_claim
                        reason: An authenticated adapter is required.
                """);

        PolicyInput anonymous = PolicyInput.builder().purposeCode("X").build();
        PolicyInput withAdapter = PolicyInput.builder().purposeCode("X").claim("identity.adapter", "oidc").build();

        assertThat(PolicyEvaluator.evaluate(policy, anonymous).code()).isEqualTo("no_adapter_claim");
        assertThat(PolicyEvaluator.evaluate(policy, withAdapter).isDefaultAllow()).isTrue();
    }

    @Test
    void explicitAllowRuleDecidesWithItsMetadata() {
        PolicySet policy = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: allow-rule
                  version: "1"
                spec:
                  rules:
                    - id: allow-support
                      clause: "UK GDPR Art. 6(1)(f)"
                      when:
                        purpose: CUSTOMER_SUPPORT
                      then:
                        effect: allow
                        code: support_allowed
                        reason: Support calls are permitted.
                """);

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(policy,
                PolicyInput.builder().purposeCode("CUSTOMER_SUPPORT").build());

        assertThat(evaluation.effect()).isEqualTo(Effect.ALLOW);
        assertThat(evaluation.ruleId()).isEqualTo("allow-support");
        assertThat(evaluation.code()).isEqualTo("support_allowed");
        assertThat(evaluation.clause()).isEqualTo("UK GDPR Art. 6(1)(f)");
        assertThat(evaluation.isDefaultAllow()).isFalse();
    }

    @Test
    void ruleWithoutConditionsMatchesAnything() {
        PolicySet policy = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: deny-all
                  version: "1"
                spec:
                  rules:
                    - id: change-freeze
                      clause: "internal change freeze"
                      then:
                        effect: block
                        code: freeze
                        reason: No calls during the change freeze.
                """);

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(policy, PolicyInput.builder().build());

        assertThat(evaluation.ruleId()).isEqualTo("change-freeze");
        assertThat(evaluation.clause()).isEqualTo("internal change freeze");
    }

    @Test
    void emptyPolicyAllowsByDefault() {
        PolicySet empty = new PolicySet(PolicySet.API_VERSION, "empty", "1", "", List.of());

        PolicyEvaluation evaluation = PolicyEvaluator.evaluate(empty, PolicyInput.builder().build());

        assertThat(evaluation.isDefaultAllow()).isTrue();
        assertThat(evaluation.policyId()).isEqualTo("empty");
    }

    @Test
    void rejectsNullArguments() {
        assertThatThrownBy(() -> PolicyEvaluator.evaluate(null, PolicyInput.builder().build()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PolicyEvaluator.evaluate(POLICY, null))
                .isInstanceOf(NullPointerException.class);
    }
}
