package group.esploro.regulus.policy.language;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NumericArgsPolicyTest {

    private static final PolicySet POLICY = PolicySets.parse("""
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: payment-policy
              version: "2026.12.2"
            spec:
              rules:
                - id: confirm-large-payment
                  clause: "internal payment controls"
                  when:
                    target:
                      kind: tool
                      id: payment
                    args:
                      amount: { gt: 10000 }
                  then:
                    effect: require_confirmation
                    code: large_payment
                    reason: Payments above 10000 need human confirmation.
                - id: block-sanctioned-channel
                  clause: "sanctions controls"
                  when:
                    target:
                      kind: tool
                      id: transfer
                    args:
                      amount: { between: [5000, 10000] }
                      currency: RUB
                  then:
                    effect: block
                    code: sanctioned_channel
                    reason: Transfers in this range and currency are blocked.
            """);

    @Test
    void numericGtMatchesOnlyStrictlyAboveTheBound() {
        PolicyEvaluation above = evaluate(toolInput("payment", "15000.50"));
        assertThat(above.effect()).isEqualTo(Effect.REQUIRE_CONFIRMATION);
        assertThat(above.ruleId()).isEqualTo("confirm-large-payment");
        assertThat(above.code()).isEqualTo("large_payment");
        assertThat(above.reason()).isEqualTo("Payments above 10000 need human confirmation.");

        assertThat(evaluate(toolInput("payment", "10000.01")).ruleId()).isEqualTo("confirm-large-payment");
        assertThat(evaluate(toolInput("payment", "10000")).isDefaultAllow()).isTrue();
        assertThat(evaluate(toolInput("payment", "9999.99")).isDefaultAllow()).isTrue();
    }

    @Test
    void decimalComparisonDoesNotRoundThroughBinaryFloatingPoint() {
        assertThat(evaluate(toolInput("payment", "10000.00000000000000000001")).ruleId())
                .isEqualTo("confirm-large-payment");
    }

    @Test
    void betweenIsInclusiveAndCombinesWithValueConditions() {
        assertThat(evaluate(transfer("5000", "RUB")).effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluate(transfer("10000", "RUB")).effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluate(transfer("4999.99", "RUB")).isDefaultAllow()).isTrue();
        assertThat(evaluate(transfer("10000.01", "RUB")).isDefaultAllow()).isTrue();
        assertThat(evaluate(transfer("5000", "EUR")).isDefaultAllow()).isTrue();
    }

    @Test
    void nonNumericArgumentFailsClosedWithAClearReason() {
        PolicyEvaluation evaluation = evaluate(toolInput("payment", "ten thousand"));

        assertThat(evaluation.effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluation.ruleId()).isEqualTo("confirm-large-payment");
        assertThat(evaluation.code()).isEqualTo(PolicyEvaluator.NUMERIC_CONDITION_INVALID);
        assertThat(evaluation.clause()).isEqualTo("internal payment controls");
        assertThat(evaluation.reason())
                .contains("args.amount")
                .contains("non-numeric")
                .doesNotContain("ten thousand");
        assertThat(evaluation.isAllowed()).isFalse();
    }

    @Test
    void missingArgumentForANumericConditionFailsClosed() {
        PolicyEvaluation evaluation = evaluate(PolicyInput.builder().target("tool", "payment").build());

        assertThat(evaluation.effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluation.code()).isEqualTo(PolicyEvaluator.NUMERIC_CONDITION_INVALID);
        assertThat(evaluation.reason()).contains("args.amount").contains("no value");
    }

    @Test
    void numericConditionsDoNotAffectCallsThatFailOtherConditions() {
        PolicyInput modelCall = PolicyInput.builder().target("model", "gemini-2.5-flash")
                .arg("amount", "not-a-number").build();
        PolicyInput otherTool = PolicyInput.builder().target("tool", "lookup")
                .arg("amount", "not-a-number").build();

        assertThat(evaluate(modelCall).isDefaultAllow()).isTrue();
        assertThat(evaluate(otherTool).isDefaultAllow()).isTrue();
    }

    @Test
    void numericConditionsDoNotAffectCallsThatFailOtherArgsConditions() {
        PolicyInput noAmount = PolicyInput.builder().target("tool", "transfer")
                .arg("currency", "EUR").build();

        assertThat(evaluate(noAmount).isDefaultAllow()).isTrue();
        assertThat(evaluate(transfer("n/a", "EUR")).isDefaultAllow()).isTrue();
    }

    @Test
    void missingArgumentStillFailsClosedWhenTheOtherArgsConditionsMatch() {
        PolicyInput noAmount = PolicyInput.builder().target("tool", "transfer")
                .arg("currency", "RUB").build();

        PolicyEvaluation evaluation = evaluate(noAmount);

        assertThat(evaluation.effect()).isEqualTo(Effect.BLOCK);
        assertThat(evaluation.ruleId()).isEqualTo("block-sanctioned-channel");
        assertThat(evaluation.code()).isEqualTo(PolicyEvaluator.NUMERIC_CONDITION_INVALID);
        assertThat(evaluation.reason()).contains("args.amount").contains("no value");
        assertThat(evaluate(transfer("n/a", "RUB")).code()).isEqualTo(PolicyEvaluator.NUMERIC_CONDITION_INVALID);
    }

    @Test
    void gteAndLteCombineAsARange() {
        PolicySet set = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: range-policy
                  version: "1"
                spec:
                  rules:
                    - id: check-range
                      clause: c
                      when:
                        args:
                          value: { gte: 0.1, lte: 0.9 }
                      then:
                        effect: block
                        code: out_of_range
                        reason: Value is in the restricted range.
                """);

        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "0.1").build()).effect())
                .isEqualTo(Effect.BLOCK);
        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "0.9").build()).effect())
                .isEqualTo(Effect.BLOCK);
        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "0.9000001").build())
                .isDefaultAllow()).isTrue();
        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "-0.1").build())
                .isDefaultAllow()).isTrue();
    }

    @Test
    void ltMatchesOnlyStrictlyBelowTheBound() {
        PolicySet set = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: lt-policy
                  version: "1"
                spec:
                  rules:
                    - id: small-transfer
                      clause: c
                      when:
                        args:
                          value: { lt: 100 }
                      then:
                        effect: require_confirmation
                        code: small_transfer
                        reason: Small transfers need confirmation.
                """);

        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "99.99").build()).effect())
                .isEqualTo(Effect.REQUIRE_CONFIRMATION);
        assertThat(PolicyEvaluator.evaluate(set, PolicyInput.builder().arg("value", "100").build())
                .isDefaultAllow()).isTrue();
    }

    private static PolicyEvaluation evaluate(PolicyInput input) {
        return PolicyEvaluator.evaluate(POLICY, input);
    }

    private static PolicyInput toolInput(String tool, String amount) {
        return PolicyInput.builder().target("tool", tool).arg("amount", amount).build();
    }

    private static PolicyInput transfer(String amount, String currency) {
        return PolicyInput.builder().target("tool", "transfer")
                .arg("amount", amount)
                .arg("currency", currency)
                .build();
    }
}
