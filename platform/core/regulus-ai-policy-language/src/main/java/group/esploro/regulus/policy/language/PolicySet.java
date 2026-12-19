package group.esploro.regulus.policy.language;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A versioned, ordered list of policy rules. Rules are evaluated in order and the first
 * matching rule decides. The set's {@code id} and {@code version} travel with every decision
 * so an audit event can name the exact policy version that decided a call.
 *
 * @param apiVersion document format version; see {@link #API_VERSION}
 * @param id         stable policy set identifier
 * @param version    policy revision, for example {@code 2026.12.1}
 * @param title      optional human-readable title
 * @param rules      ordered rules; empty means the set allows everything
 */
public record PolicySet(
        String apiVersion,
        String id,
        String version,
        String title,
        List<PolicyRule> rules) {

    /** The only policy document format version this module reads and writes. */
    public static final String API_VERSION = "regulus.esploro.io/v1";

    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9._+-]*$");

    public PolicySet {
        Objects.requireNonNull(apiVersion, "apiVersion");
        if (!API_VERSION.equals(apiVersion)) {
            throw new IllegalArgumentException(
                    "unsupported apiVersion '" + apiVersion + "' (expected " + API_VERSION + ")");
        }
        Objects.requireNonNull(id, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "id '" + id + "' must match " + ID.pattern() + " (lowercase letters, digits, '.', '_' or '-')");
        }
        Objects.requireNonNull(version, "version");
        if (version.isBlank()) {
            throw new IllegalArgumentException("version must not be blank");
        }
        title = title == null ? "" : title;
        Objects.requireNonNull(rules, "rules");
        rules = List.copyOf(rules);
        Set<String> ids = new HashSet<>();
        for (PolicyRule rule : rules) {
            if (rule == null) {
                throw new IllegalArgumentException("rules must not contain null");
            }
            if (!ids.add(rule.id())) {
                throw new IllegalArgumentException("duplicate rule id '" + rule.id() + "'");
            }
        }
    }

    /**
     * Binds shipped-rule templates to an active compliance profile.
     *
     * <p>Rules without a {@code mechanism} are kept as authored. A rule with a {@code mechanism}
     * is kept only when {@code bindingClauses} contains that mechanism; its
     * {@code ${binding}} clause is replaced by the bound clause, and {@code ${clause}} and
     * {@code ${profile}} placeholders in its reason are replaced.
     *
     * @param bindingClauses mechanism name to the clause the active profile binds it to
     * @param profileName    display name of the active profile, substituted for {@code ${profile}}
     * @return the effective policy set for that profile
     * @throws IllegalArgumentException when a kept rule still has an unresolved placeholder or
     *                                  lacks a required clause
     */
    public PolicySet bind(Map<String, String> bindingClauses, String profileName) {
        Objects.requireNonNull(bindingClauses, "bindingClauses");
        List<PolicyRule> bound = new ArrayList<>();
        for (PolicyRule rule : rules) {
            if (rule.mechanism() != null && !bindingClauses.containsKey(rule.mechanism())) {
                continue;
            }
            String clause = PolicyRule.BINDING_PLACEHOLDER.equals(rule.clause())
                    ? bindingClauses.get(rule.mechanism())
                    : rule.clause();
            if (clause != null && clause.isBlank()) {
                clause = null;
            }
            if (clause == null && rule.then().effect() != Effect.ALLOW) {
                throw new IllegalArgumentException(
                        "rule '" + rule.id() + "': a " + rule.then().effect().yamlName()
                                + " outcome requires clause (no clause bound to mechanism '"
                                + rule.mechanism() + "')");
            }
            if (clause != null && clause.contains("${")) {
                throw new IllegalArgumentException(
                        "rule '" + rule.id() + "': bound clause contains an unresolved placeholder: " + clause);
            }
            String reason = rule.then().reason();
            if (reason != null) {
                reason = reason
                        .replace(PolicyRule.CLAUSE_PLACEHOLDER, clause == null ? "" : clause)
                        .replace(PolicyRule.PROFILE_PLACEHOLDER, profileName == null ? "" : profileName);
                if (reason.contains("${")) {
                    throw new IllegalArgumentException(
                            "rule '" + rule.id() + "': reason contains an unresolved placeholder: " + reason);
                }
            }
            bound.add(new PolicyRule(rule.id(), rule.description(), rule.mechanism(), clause, rule.when(),
                    new PolicyOutcome(rule.then().effect(), rule.then().code(), reason)));
        }
        return new PolicySet(apiVersion, id, version, title, bound);
    }

    /** The rules indexed by id, in declaration order. */
    public Map<String, PolicyRule> rulesById() {
        Map<String, PolicyRule> byId = new LinkedHashMap<>();
        rules.forEach(rule -> byId.put(rule.id(), rule));
        return byId;
    }
}
