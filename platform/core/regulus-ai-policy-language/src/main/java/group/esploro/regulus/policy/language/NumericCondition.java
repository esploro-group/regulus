package group.esploro.regulus.policy.language;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A condition that compares a field, read as a decimal number, with one or more numeric
 * bounds. All comparisons must hold for a value to match ({@code gte: 10} with {@code lt: 100}
 * means {@code 10 <= x < 100}); a list of values matches when at least one value satisfies
 * every comparison.
 *
 * <p>Comparison uses {@link BigDecimal}, so {@code 10000} equals {@code 10000.00} and values
 * such as {@code 0.1} are not rounded through binary floating point. A value that is not a
 * number never matches and is reported by {@link #invalidValue(Set)} so the evaluator can fail
 * closed.
 *
 * @param comparisons the numeric comparisons, at least one
 */
public record NumericCondition(List<Comparison> comparisons) implements Condition {

    /** The supported numeric operators. */
    public enum Operator {
        GT("gt"),
        GTE("gte"),
        LT("lt"),
        LTE("lte"),
        BETWEEN("between");

        private final String yamlName;

        Operator(String yamlName) {
            this.yamlName = yamlName;
        }

        /** The spelling used in policy YAML. */
        public String yamlName() {
            return yamlName;
        }

        /** Parses an operator spelling such as {@code gt} or {@code between}. */
        public static Operator fromYaml(String value) {
            String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
            for (Operator operator : values()) {
                if (operator.yamlName.equals(normalized)) {
                    return operator;
                }
            }
            throw new IllegalArgumentException("unknown numeric operator '" + value + "'");
        }
    }

    /**
     * One comparison: {@code value <op> first}, or {@code first <= value <= second} for
     * {@link Operator#BETWEEN}.
     *
     * @param operator the comparison
     * @param first    the bound, or the lower bound for {@code between}
     * @param second   the upper bound for {@code between}; must be {@code null} otherwise
     */
    public record Comparison(Operator operator, BigDecimal first, BigDecimal second) {

        public Comparison {
            Objects.requireNonNull(operator, "operator");
            Objects.requireNonNull(first, "first");
            if (operator == Operator.BETWEEN) {
                Objects.requireNonNull(second, "second");
                if (second.compareTo(first) < 0) {
                    throw new IllegalArgumentException("between needs lower <= upper, got "
                            + first.toPlainString() + ".." + second.toPlainString());
                }
            } else if (second != null) {
                throw new IllegalArgumentException(operator.yamlName() + " takes a single bound");
            }
        }

        /** Whether {@code value} satisfies this comparison. */
        boolean test(BigDecimal value) {
            int lower = value.compareTo(first);
            return switch (operator) {
                case GT -> lower > 0;
                case GTE -> lower >= 0;
                case LT -> lower < 0;
                case LTE -> lower <= 0;
                case BETWEEN -> lower >= 0 && value.compareTo(second) <= 0;
            };
        }
    }

    public NumericCondition {
        Objects.requireNonNull(comparisons, "comparisons");
        if (comparisons.isEmpty()) {
            throw new IllegalArgumentException("a numeric condition needs at least one comparison");
        }
        comparisons = List.copyOf(comparisons);
    }

    /** Reads {@code text} as a decimal number, or returns {@code null} when it is not one. */
    public static BigDecimal parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public boolean matches(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String raw : values) {
            BigDecimal value = parse(raw);
            if (value != null && satisfiesAll(value)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String invalidValue(Set<String> values) {
        if (values == null) {
            return null;
        }
        for (String raw : values) {
            if (parse(raw) == null) {
                return raw;
            }
        }
        return null;
    }

    private boolean satisfiesAll(BigDecimal value) {
        for (Comparison comparison : comparisons) {
            if (!comparison.test(value)) {
                return false;
            }
        }
        return true;
    }

    /** Builds a condition from one entry per operator, for tests and programmatic callers. */
    public static Builder builder() {
        return new Builder();
    }

    /** Collects comparisons for a {@link NumericCondition}. */
    public static final class Builder {
        private final List<Comparison> comparisons = new ArrayList<>();

        public Builder gt(String bound) {
            return add(Operator.GT, bound, null);
        }

        public Builder gte(String bound) {
            return add(Operator.GTE, bound, null);
        }

        public Builder lt(String bound) {
            return add(Operator.LT, bound, null);
        }

        public Builder lte(String bound) {
            return add(Operator.LTE, bound, null);
        }

        public Builder between(String lower, String upper) {
            return add(Operator.BETWEEN, lower, upper);
        }

        private Builder add(Operator operator, String first, String upper) {
            BigDecimal a = parse(first);
            if (a == null) {
                throw new IllegalArgumentException(operator.yamlName() + " needs a numeric bound, got '" + first + "'");
            }
            BigDecimal b = null;
            if (upper != null) {
                b = parse(upper);
                if (b == null) {
                    throw new IllegalArgumentException("between needs a numeric upper bound, got '" + upper + "'");
                }
            }
            comparisons.add(new Comparison(operator, a, b));
            return this;
        }

        public NumericCondition build() {
            return new NumericCondition(comparisons);
        }
    }
}
