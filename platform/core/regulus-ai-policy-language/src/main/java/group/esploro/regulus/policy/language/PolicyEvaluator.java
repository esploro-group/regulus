package group.esploro.regulus.policy.language;

import java.util.Objects;

/**
 * Evaluates a {@link PolicySet} against one {@link PolicyInput}.
 *
 * <p>Rules are tried in declaration order and the first matching rule decides. When no rule
 * matches, the call is allowed and the evaluation is marked {@link
 * PolicyEvaluation#isDefaultAllow() default} ({@code ruleId} is null).
 *
 * <p>A numeric condition ({@code when.args.<name>} with {@code gt}, {@code gte}, {@code lt},
 * {@code lte} or {@code between}) fails closed: when the rule's other conditions match but the
 * argument is missing or not a number, evaluation stops with a {@link Effect#BLOCK} carrying
 * code {@value #NUMERIC_CONDITION_INVALID} and a reason naming the argument but never its value
 * (refusal reasons are written to the audit log).
 *
 * <p>Evaluation is pure: it reads no clock, no I/O and no thread-local state, so the same
 * input always yields the same decision.
 */
public final class PolicyEvaluator {

    /** Code on the block returned when a numeric condition receives a non-numeric or missing value. */
    public static final String NUMERIC_CONDITION_INVALID = "numeric_condition_invalid";

    private PolicyEvaluator() {
    }

    /**
     * Evaluates {@code policy} against {@code input}.
     *
     * @throws NullPointerException when either argument is null
     */
    public static PolicyEvaluation evaluate(PolicySet policy, PolicyInput input) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(input, "input");
        for (PolicyRule rule : policy.rules()) {
            String invalid = rule.when().invalidNumericReason(input);
            if (invalid != null) {
                return new PolicyEvaluation(
                        Effect.BLOCK,
                        rule.id(),
                        NUMERIC_CONDITION_INVALID,
                        invalid,
                        rule.clause(),
                        policy.id(),
                        policy.version());
            }
            if (rule.when().matches(input)) {
                return new PolicyEvaluation(
                        rule.then().effect(),
                        rule.id(),
                        rule.then().code(),
                        rule.then().reason(),
                        rule.clause(),
                        policy.id(),
                        policy.version());
            }
        }
        return new PolicyEvaluation(Effect.ALLOW, null, null, null, null, policy.id(), policy.version());
    }
}
