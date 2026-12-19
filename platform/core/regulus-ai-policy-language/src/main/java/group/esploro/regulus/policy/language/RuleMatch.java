package group.esploro.regulus.policy.language;

import java.util.Map;
import java.util.Set;

/**
 * What a rule matches on. A {@code null} condition does not constrain the field; maps are
 * empty when no claim or attribute is constrained. Every populated condition must match
 * (logical AND); a condition listing several values matches when any of them is present.
 *
 * @param tenant       caller tenant ({@code regulus.tenant})
 * @param jurisdiction caller jurisdiction ({@code regulus.jurisdiction})
 * @param purpose      purpose code of the call
 * @param targetKind   {@code model}, {@code tool} or another target kind
 * @param targetId     model id or tool name
 * @param claims       identity claims, for example {@code roles}, {@code purposes}, {@code identity.adapter}
 * @param attributes   request attributes, for example {@code vulnerable_customer}
 */
public record RuleMatch(
        ValueCondition tenant,
        ValueCondition jurisdiction,
        ValueCondition purpose,
        ValueCondition targetKind,
        ValueCondition targetId,
        Map<String, ValueCondition> claims,
        Map<String, ValueCondition> attributes) {

    /** A match block that constrains nothing: the rule matches every call. */
    public static final RuleMatch ANY = new RuleMatch(null, null, null, null, null, Map.of(), Map.of());

    public RuleMatch {
        claims = claims == null ? Map.of() : Map.copyOf(claims);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    /** Whether {@code input} satisfies every condition in this match block. */
    public boolean matches(PolicyInput input) {
        return matchesScalar(tenant, input.tenant())
                && matchesScalar(jurisdiction, input.jurisdiction())
                && matchesScalar(purpose, input.purposeCode())
                && matchesScalar(targetKind, input.targetKind())
                && matchesScalar(targetId, input.targetId())
                && matchesClaims(input.claims())
                && matchesAttributes(input.attributes());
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

    private static boolean matchesScalar(ValueCondition condition, String value) {
        if (condition == null) {
            return true;
        }
        Set<String> values = value == null || value.isBlank() ? Set.of() : Set.of(value);
        return condition.matches(values);
    }
}
