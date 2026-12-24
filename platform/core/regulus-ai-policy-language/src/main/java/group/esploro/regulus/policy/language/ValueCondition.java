package group.esploro.regulus.policy.language;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * One condition on a policy input field: either "the field has one of these values" or
 * "the field is absent or blank".
 *
 * @param anyOf  values at least one of which the field must hold (empty when {@code absent} is true)
 * @param absent when true, matches when the field has no value (missing or blank)
 */
public record ValueCondition(Set<String> anyOf, boolean absent) implements Condition {

    public ValueCondition {
        Objects.requireNonNull(anyOf, "anyOf");
        anyOf = Set.copyOf(new LinkedHashSet<>(anyOf));
        if (absent && !anyOf.isEmpty()) {
            throw new IllegalArgumentException("a condition cannot be both absent and match values");
        }
        if (!absent && anyOf.isEmpty()) {
            throw new IllegalArgumentException("a condition needs at least one value or absent: true");
        }
    }

    /** Matches when the field equals one of {@code values} (or, for set-valued claims, contains one). */
    public static ValueCondition anyOf(Collection<String> values) {
        Objects.requireNonNull(values, "values");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("a condition needs at least one value");
        }
        return new ValueCondition(new LinkedHashSet<>(values), false);
    }

    /** Matches when the field is missing or blank. */
    public static ValueCondition missing() {
        return new ValueCondition(Set.of(), true);
    }

    /** Whether the field, seen as a set of values, satisfies this condition. */
    @Override
    public boolean matches(Set<String> values) {
        if (absent) {
            return values.isEmpty();
        }
        for (String value : values) {
            if (anyOf.contains(value)) {
                return true;
            }
        }
        return false;
    }
}
