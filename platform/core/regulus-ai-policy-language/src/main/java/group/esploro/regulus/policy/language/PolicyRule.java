package group.esploro.regulus.policy.language;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One rule: match a call, then allow it, block it or require human confirmation.
 *
 * @param id          stable identifier cited in audit records
 * @param description optional human-readable summary
 * @param mechanism   optional Regulus mechanism name; set only on shipped rule templates that
 *                    are bound to the active compliance profile's control binding
 * @param clause      regulation clause the decision cites; may be the {@code ${binding}}
 *                    placeholder on a template rule
 * @param when        conditions on the call; {@link RuleMatch#ANY} matches every call
 * @param then        outcome when the conditions match
 */
public record PolicyRule(
        String id,
        String description,
        String mechanism,
        String clause,
        RuleMatch when,
        PolicyOutcome then) {

    /** Placeholder a template rule uses for the clause bound to its mechanism. */
    public static final String BINDING_PLACEHOLDER = "${binding}";

    /** Placeholder in a reason, replaced by the resolved clause. */
    public static final String CLAUSE_PLACEHOLDER = "${clause}";

    /** Placeholder in a reason, replaced by the active profile's display name. */
    public static final String PROFILE_PLACEHOLDER = "${profile}";

    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9._-]*$");
    private static final Pattern MECHANISM = Pattern.compile("^[a-z0-9][a-z0-9-]*$");

    public PolicyRule {
        Objects.requireNonNull(id, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "id '" + id + "' must match " + ID.pattern() + " (lowercase letters, digits, '.', '_' or '-')");
        }
        description = description == null ? "" : description;
        if (mechanism != null && !MECHANISM.matcher(mechanism).matches()) {
            throw new IllegalArgumentException(
                    "mechanism '" + mechanism + "' must match " + MECHANISM.pattern());
        }
        Objects.requireNonNull(when, "when");
        Objects.requireNonNull(then, "then");
        validateClause(clause, mechanism);
        validateReason(then.reason(), clause);
        if (then.effect() != Effect.ALLOW && (clause == null || clause.isBlank())) {
            throw new IllegalArgumentException(
                    "a " + then.effect().yamlName() + " outcome requires clause");
        }
    }

    private static void validateClause(String clause, String mechanism) {
        if (clause == null) {
            return;
        }
        if (clause.isBlank()) {
            throw new IllegalArgumentException("clause must not be blank (omit it instead)");
        }
        if (clause.indexOf("${") < 0) {
            return;
        }
        if (!clause.contains(BINDING_PLACEHOLDER)) {
            throw new IllegalArgumentException(
                    "clause may only use the " + BINDING_PLACEHOLDER + " placeholder, or a literal clause");
        }
        if (!clause.equals(BINDING_PLACEHOLDER)) {
            throw new IllegalArgumentException(
                    "clause must be a literal or exactly " + BINDING_PLACEHOLDER + ", not '" + clause + "'");
        }
        if (mechanism == null) {
            throw new IllegalArgumentException(
                    "clause " + BINDING_PLACEHOLDER + " is only allowed on a rule with a mechanism");
        }
    }

    private static void validateReason(String reason, String clause) {
        if (reason == null || reason.indexOf("${") < 0) {
            return;
        }
        String stripped = reason.replace(CLAUSE_PLACEHOLDER, "").replace(PROFILE_PLACEHOLDER, "");
        if (stripped.contains("${")) {
            throw new IllegalArgumentException(
                    "reason may only use " + CLAUSE_PLACEHOLDER + " and " + PROFILE_PLACEHOLDER + " placeholders");
        }
        if (reason.contains(CLAUSE_PLACEHOLDER) && clause == null) {
            throw new IllegalArgumentException(
                    "reason uses " + CLAUSE_PLACEHOLDER + " but the rule has no clause");
        }
    }
}
