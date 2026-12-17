package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.policy.model.PolicyContext;

/**
 * Decides whether a model call or tool call satisfies the active profile.
 *
 * <p>The decider sees a {@link PolicyContext}: the purpose code, the user, and attributes. The
 * ADK plugins set {@link #TARGET_KIND} ({@code "model"} or {@code "tool"}) and
 * {@link #TARGET_ID} (model id or tool name), plus every {@code regulus.attr.*} entry from the
 * ADK session state with the prefix removed (for example {@code vulnerable_customer}). Build one
 * from a canonical {@code Identity} with {@code PolicyContextBridge.toPolicyModel(...)}.
 *
 * <p>Default implementation reads {@link ComplianceProfile#controls()} and
 * enforces the mechanisms whose {@code mechanism} string matches a known
 * policy guard ({@code purpose-binding}, {@code automated-decisions-safeguards},
 * {@code vulnerable-customer-handling}).
 */
@FunctionalInterface
public interface PolicyDecider {

    /** Attribute naming what is being invoked: {@code "model"} or {@code "tool"}. */
    String TARGET_KIND = "regulus.target_kind";

    /** Attribute naming the model id or tool name being invoked. */
    String TARGET_ID = "regulus.target_id";

    PolicyDecision decide(PolicyContext context);

    static PolicyDecider fromProfile(ComplianceProfile profile) {
        return context -> DefaultPolicyEngine.evaluate(profile, context);
    }
}
