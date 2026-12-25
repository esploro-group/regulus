package group.esploro.regulus.policy.language;

import java.util.Map;
import java.util.Set;

/**
 * What a rule matches on. A {@code null} condition does not constrain the field; maps are
 * empty when no claim, attribute or tool argument is constrained. Every populated condition
 * must match (logical AND); a condition listing several values matches when any of them is
 * present.
 *
 * @param tenant       caller tenant ({@code regulus.tenant})
 * @param jurisdiction caller jurisdiction ({@code regulus.jurisdiction})
 * @param purpose      purpose code of the call
 * @param targetKind   {@code model}, {@code tool} or another target kind
 * @param targetId     model id or tool name
 * @param claims       identity claims, for example {@code roles}, {@code purposes}, {@code identity.adapter}
 * @param attributes   request attributes, for example {@code vulnerable_customer}
 * @param args         tool arguments, for example {@code amount} or a nested {@code order.total};
 *                     values accept {@link ValueCondition} and {@link NumericCondition}
 */
public record RuleMatch(
        ValueCondition tenant,
        ValueCondition jurisdiction,
        ValueCondition purpose,
        ValueCondition targetKind,
        ValueCondition targetId,
        Map<String, ValueCondition> claims,
        Map<String, ValueCondition> attributes,
        Map<String, Condition> args) {

    /** A match block that constrains nothing: the rule matches every call. */
    public static final RuleMatch ANY =
            new RuleMatch(null, null, null, null, null, Map.of(), Map.of(), Map.of());

    /** Compatibility constructor for match blocks without tool arguments. */
    public RuleMatch(ValueCondition tenant, ValueCondition jurisdiction, ValueCondition purpose,
                     ValueCondition targetKind, ValueCondition targetId,
                     Map<String, ValueCondition> claims, Map<String, ValueCondition> attributes) {
        this(tenant, jurisdiction, purpose, targetKind, targetId, claims, attributes, Map.of());
    }

    public RuleMatch {
        claims = claims == null ? Map.of() : Map.copyOf(claims);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        // Preserve declaration order so fail-closed reasons name the first failing argument deterministically.
        args = args == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(args));
    }

    /** Whether {@code input} satisfies every condition in this match block. */
    public boolean matches(PolicyInput input) {
        return matchesScalar(tenant, input.tenant())
                && matchesScalar(jurisdiction, input.jurisdiction())
                && matchesScalar(purpose, input.purposeCode())
                && matchesScalar(targetKind, input.targetKind())
                && matchesScalar(targetId, input.targetId())
                && matchesClaims(input.claims())
                && matchesAttributes(input.attributes())
                && matchesArgs(input.args());
    }

    /**
     * Why a numeric {@code args} condition cannot be evaluated against {@code input}, or
     * {@code null} when every numeric condition has a numeric value (or when the rule's other
     * conditions do not match, so the rule does not apply to this call).
     *
     * <p>The evaluator fails closed on a non-null reason: a rule that should apply but whose
     * numeric condition received a missing or non-numeric argument produces a block with this
     * text instead of silently falling through to the default allow.
     */
    public String invalidNumericReason(PolicyInput input) {
        if (args.isEmpty()) {
            return null;
        }
        if (!matchesOtherConditions(input)) {
            return null;
        }
        for (Map.Entry<String, Condition> entry : args.entrySet()) {
            if (!(entry.getValue() instanceof NumericCondition numeric)) {
                continue;
            }
            String actual = input.args().get(entry.getKey());
            if (actual == null || actual.isBlank()) {
                return "numeric condition 'args." + entry.getKey() + "' has no value";
            }
            if (numeric.invalidValue(Set.of(actual)) != null) {
                // Never echo the argument value: refusal reasons are written to the audit log.
                return "numeric condition 'args." + entry.getKey()
                        + "' received a non-numeric value";
            }
        }
        return null;
    }

    private boolean matchesOtherConditions(PolicyInput input) {
        return matchesScalar(tenant, input.tenant())
                && matchesScalar(jurisdiction, input.jurisdiction())
                && matchesScalar(purpose, input.purposeCode())
                && matchesScalar(targetKind, input.targetKind())
                && matchesScalar(targetId, input.targetId())
                && matchesClaims(input.claims())
                && matchesAttributes(input.attributes())
                && matchesNonNumericArgs(input.args());
    }

    private boolean matchesNonNumericArgs(Map<String, String> argValues) {
        for (Map.Entry<String, Condition> entry : args.entrySet()) {
            if (!(entry.getValue() instanceof NumericCondition) && !matchesArg(entry, argValues)) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesClaims(Map<String, Set<String>> claimValues) {
        for (Map.Entry<String, ValueCondition> entry : claims.entrySet()) {
            Set<String> actual = claimValues.getOrDefault(entry.getKey(), Set.of());
            if (!entry.getValue().matches(actual)) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesAttributes(Map<String, String> attributeValues) {
        for (Map.Entry<String, ValueCondition> entry : attributes.entrySet()) {
            String actual = attributeValues.get(entry.getKey());
            Set<String> values = actual == null || actual.isBlank() ? Set.of() : Set.of(actual);
            if (!entry.getValue().matches(values)) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesArgs(Map<String, String> argValues) {
        for (Map.Entry<String, Condition> entry : args.entrySet()) {
            if (!matchesArg(entry, argValues)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesArg(Map.Entry<String, Condition> entry, Map<String, String> argValues) {
        String actual = argValues.get(entry.getKey());
        Set<String> values = actual == null || actual.isBlank() ? Set.of() : Set.of(actual);
        return entry.getValue().matches(values);
    }

    private static boolean matchesScalar(ValueCondition condition, String value) {
        if (condition == null) {
            return true;
        }
        Set<String> values = value == null || value.isBlank() ? Set.of() : Set.of(value);
        return condition.matches(values);
    }
}
