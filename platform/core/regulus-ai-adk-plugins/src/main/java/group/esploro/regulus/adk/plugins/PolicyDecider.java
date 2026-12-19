package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.policy.language.PolicyEvaluation;
import group.esploro.regulus.policy.language.PolicyEvaluator;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.model.PolicyContext;

import java.util.Objects;

/**
 * Decides whether a model call or tool call satisfies the active profile or an explicit
 * policy rule set.
 *
 * <p>The decider sees a {@link PolicyContext}: the purpose code, the user, and attributes. The
 * ADK plugins set {@link #TARGET_KIND} ({@code "model"} or {@code "tool"}) and
 * {@link #TARGET_ID} (model id or tool name), plus every {@code regulus.attr.*} entry from the
 * ADK session state with the prefix removed (for example {@code vulnerable_customer}). Build one
 * from a canonical {@code Identity} with {@code PolicyContextBridge.toPolicyModel(...)}; that
 * bridge records the identity's tenant ({@code regulus.tenant}), jurisdiction
 * ({@code regulus.jurisdiction}), roles, purpose codes, lawful bases, principal type and
 * adapter as {@code regulus.*} attributes, which rules can match as claims.
 *
 * <p>{@link #fromProfile(ComplianceProfile)} evaluates the shipped rules for the built-in
 * mechanisms the profile binds ({@code purpose-binding},
 * {@code automated-decisions-safeguards}, {@code vulnerable-customer-handling}), with each
 * rule's clause taken from the profile's {@code ControlBinding}.
 * {@link #fromPolicySet(PolicySet)} evaluates any policy set written in the Regulus policy
 * language (YAML, parsed with {@code PolicySets}); a set may contain both custom rules and the
 * shipped rules.
 *
 * <p>Evaluation is pure and deterministic: rules are tried in order, the first match decides,
 * and no match allows the call. A decision carries the rule id, code, reason and clause of
 * the rule that decided.
 */
@FunctionalInterface
public interface PolicyDecider {

    /** Attribute naming what is being invoked: {@code "model"} or {@code "tool"}. */
    String TARGET_KIND = "regulus.target_kind";

    /** Attribute naming the model id or tool name being invoked. */
    String TARGET_ID = "regulus.target_id";

    PolicyDecision decide(PolicyContext context);

    /**
     * Decides with the shipped rules bound to {@code profile}'s controls. Mechanisms the
     * profile does not bind are not enforced.
     */
    static PolicyDecider fromProfile(ComplianceProfile profile) {
        return DefaultPolicyEngine.decider(profile);
    }

    /**
     * Decides with an explicit policy set. The context is mapped to a
     * {@link group.esploro.regulus.policy.language.PolicyInput} and evaluated by
     * {@link PolicyEvaluator}.
     */
    static PolicyDecider fromPolicySet(PolicySet policySet) {
        Objects.requireNonNull(policySet, "policySet");
        return context -> toDecision(PolicyEvaluator.evaluate(policySet, PolicyContexts.toInput(context)));
    }

    /** Maps a policy-language evaluation onto the ADK-facing decision type. */
    static PolicyDecision toDecision(PolicyEvaluation evaluation) {
        Objects.requireNonNull(evaluation, "evaluation");
        return switch (evaluation.effect()) {
            case ALLOW -> PolicyDecision.ALLOW;
            case BLOCK -> new PolicyDecision.Block(
                    evaluation.code(), evaluation.reason(), evaluation.clause());
            case REQUIRE_CONFIRMATION -> new PolicyDecision.RequireConfirmation(
                    evaluation.code(), evaluation.reason(), evaluation.clause());
        };
    }
}
