package group.esploro.regulus.policy.language;

import java.util.Set;

/**
 * One condition on a policy input field.
 *
 * <p>Two kinds exist: {@link ValueCondition} (the field has one of a set of values, or is
 * absent) and {@link NumericCondition} (the field, read as a decimal number, satisfies numeric
 * comparisons). A condition never throws on malformed input: it reports a non-match, and for
 * numeric conditions {@link #invalidValue(Set)} names the value that could not be compared so
 * the evaluator can fail closed with a clear reason.
 */
public sealed interface Condition permits ValueCondition, NumericCondition {

    /**
     * Whether the field, seen as a set of values, satisfies this condition. Never throws: a
     * value that cannot be interpreted returns {@code false}.
     */
    boolean matches(Set<String> values);

    /**
     * The first value that cannot be interpreted by this condition, or {@code null} when every
     * value is valid (or the condition has no interpretation step). An empty set has no invalid
     * value; callers decide whether a missing value is a non-match or a failure.
     */
    default String invalidValue(Set<String> values) {
        return null;
    }
}
