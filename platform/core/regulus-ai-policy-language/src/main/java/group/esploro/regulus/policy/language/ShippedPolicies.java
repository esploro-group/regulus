package group.esploro.regulus.policy.language;

import java.util.Map;

/**
 * The policy rules Regulus ships for its built-in mechanisms.
 *
 * <p>{@code builtin-policy.yaml} is a rule template: each built-in mechanism
 * ({@code purpose-binding}, {@code automated-decisions-safeguards},
 * {@code vulnerable-customer-handling}) is an ordinary rule whose clause is supplied by the
 * active compliance profile's control binding. {@link #bind(Map, String)} keeps only the
 * rules whose mechanism the profile binds, so a profile that does not require a mechanism
 * does not enforce it.
 */
public final class ShippedPolicies {

    private static final PolicySet TEMPLATE = PolicySets.parseResource("/policies/builtin-policy.yaml");

    private ShippedPolicies() {
    }

    /** The unbound template, with {@code ${binding}} clauses and {@code ${profile}} reasons. */
    public static PolicySet template() {
        return TEMPLATE;
    }

    /**
     * Binds the shipped rules to the active profile's mechanism-to-clause map. The result is
     * suitable for {@link PolicyEvaluator}.
     *
     * @param bindingClauses mechanism name to clause, for example {@code purpose-binding -> Art. 5(1)(b)}
     * @param profileName    active profile display name, substituted for {@code ${profile}}
     */
    public static PolicySet bind(Map<String, String> bindingClauses, String profileName) {
        return TEMPLATE.bind(bindingClauses, profileName);
    }
}
