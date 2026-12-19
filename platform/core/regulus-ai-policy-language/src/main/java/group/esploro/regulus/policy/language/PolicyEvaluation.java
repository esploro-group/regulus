package group.esploro.regulus.policy.language;

/**
 * The outcome of evaluating a policy set against one call.
 *
 * @param effect        allow, block or require confirmation
 * @param ruleId        the rule that decided, or null when no rule matched and the default allow applied
 * @param code          stable reason code from the deciding rule, or null
 * @param reason        human-readable reason from the deciding rule, or null
 * @param clause        regulation clause cited by the deciding rule, or null
 * @param policyId      id of the evaluated policy set
 * @param policyVersion version of the evaluated policy set
 */
public record PolicyEvaluation(
        Effect effect,
        String ruleId,
        String code,
        String reason,
        String clause,
        String policyId,
        String policyVersion) {

    public boolean isAllowed() {
        return effect == Effect.ALLOW;
    }

    /** True when no rule matched and the default allow applied. */
    public boolean isDefaultAllow() {
        return effect == Effect.ALLOW && ruleId == null;
    }
}
