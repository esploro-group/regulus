package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ControlBinding;
import group.esploro.regulus.policy.language.ShippedPolicies;
import group.esploro.regulus.policy.model.PolicyContext;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Evaluates the active profile's policy guards through the policy language.
 *
 * <p>The three mechanisms the engine enforces are shipped as rules in
 * {@code builtin-policy.yaml} and bound here to the active profile's control bindings:
 * {@code purpose-binding} (block a call without a purpose code),
 * {@code automated-decisions-safeguards} (confirm model calls flagged with
 * {@code automated_legal_effect}) and {@code vulnerable-customer-handling} (confirm calls
 * flagged with {@code vulnerable_customer}). Each decision cites the clause of the active
 * profile's binding.
 */
final class DefaultPolicyEngine {

    private DefaultPolicyEngine() {
    }

    /** Builds a decider over the shipped rules bound to {@code profile}'s controls. */
    static PolicyDecider decider(ComplianceProfile profile) {
        Objects.requireNonNull(profile, "profile");
        Map<String, String> clauses = new LinkedHashMap<>();
        for (ControlBinding binding : profile.controls()) {
            clauses.putIfAbsent(binding.mechanism(), binding.clause());
        }
        return PolicyDecider.fromPolicySet(ShippedPolicies.bind(clauses, profile.displayName()));
    }

    /** Evaluates one call against {@code profile}. Prefer {@link #decider(ComplianceProfile)} in loops. */
    static PolicyDecision evaluate(ComplianceProfile profile, PolicyContext context) {
        return decider(profile).decide(context);
    }
}
