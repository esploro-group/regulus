package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.policy.language.PolicyInput;
import group.esploro.regulus.policy.model.PolicyContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Maps the policy-model {@link PolicyContext} onto the policy language's
 * {@link PolicyInput}.
 *
 * <p>Fields are resolved from the conventions the ADK plugins and
 * {@code PolicyContextBridge} already use:
 * <ul>
 *   <li>{@code regulus.tenant}, {@code regulus.jurisdiction}, the purpose code,
 *       {@code regulus.target_kind} and {@code regulus.target_id} become the dedicated
 *       input fields;</li>
 *   <li>other {@code regulus.*} attributes are identity claims: the {@code regulus.} prefix is
 *       removed, and an attribute that starts with {@code regulus.claims.} exposes the claim
 *       extension name after that prefix; comma-separated values (roles, purposes, lawful
 *       bases) are split into separate claim values;</li>
 *   <li>all remaining scalar attributes (string, boolean, number) are request attributes as
 *       strings; other values are dropped with a warning.</li>
 * </ul>
 */
final class PolicyContexts {

    private static final Logger log = LoggerFactory.getLogger(PolicyContexts.class);

    static final String IDENTITY_PREFIX = "regulus.";
    static final String EXTENSION_PREFIX = "regulus.claims.";
    static final String TENANT = "regulus.tenant";
    static final String JURISDICTION = "regulus.jurisdiction";
    static final String ARGS_PREFIX = "args.";

    private static final Set<String> DEDICATED_FIELDS =
            Set.of(TENANT, JURISDICTION, PolicyDecider.TARGET_KIND, PolicyDecider.TARGET_ID);

    private PolicyContexts() {
    }

    static PolicyInput toInput(PolicyContext context) {
        Objects.requireNonNull(context, "context");
        Map<String, Object> attributes = context.getAttributes();
        Map<String, Set<String>> claims = new LinkedHashMap<>();
        Map<String, String> requestAttributes = new LinkedHashMap<>();
        Map<String, String> args = new LinkedHashMap<>();
        attributes.forEach((key, value) -> {
            if (key != null && key.startsWith(ARGS_PREFIX)) {
                String name = key.substring(ARGS_PREFIX.length());
                String text = value == null ? null : String.valueOf(value);
                if (!name.isBlank() && text != null) {
                    args.put(name, text);
                }
                return;
            }
            classify(key, value, claims, requestAttributes);
        });

        return new PolicyInput(
                scalar(attributes.get(TENANT)),
                scalar(attributes.get(JURISDICTION)),
                context.getPurposeCode().orElse(null),
                scalar(attributes.get(PolicyDecider.TARGET_KIND)),
                scalar(attributes.get(PolicyDecider.TARGET_ID)),
                claims,
                requestAttributes,
                args);
    }

    private static void classify(
            String key,
            Object value,
            Map<String, Set<String>> claims,
            Map<String, String> requestAttributes) {
        if (key == null || value == null || DEDICATED_FIELDS.contains(key)) {
            return;
        }
        Optional<String> claimName = claimName(key);
        if (claimName.isPresent()) {
            addClaim(claims, claimName.get(), String.valueOf(value));
            return;
        }
        String text = attributeValue(key, value);
        if (text != null) {
            requestAttributes.put(key, text);
        }
    }

    /** Converts a scalar policy attribute to text, dropping non-scalar values with a warning. */
    static String attributeValue(String key, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Boolean || value instanceof Number) {
            return String.valueOf(value);
        }
        log.warn("Dropping non-scalar policy attribute '{}' of type {}", key, value.getClass().getName());
        return null;
    }

    /** The claim name a {@code regulus.*} attribute exposes, or empty for a request attribute. */
    private static Optional<String> claimName(String key) {
        if (key.startsWith(EXTENSION_PREFIX)) {
            return Optional.of(key.substring(EXTENSION_PREFIX.length()));
        }
        if (key.startsWith(IDENTITY_PREFIX)) {
            return Optional.of(key.substring(IDENTITY_PREFIX.length()));
        }
        return Optional.empty();
    }

    private static void addClaim(Map<String, Set<String>> claims, String name, String value) {
        if (name.isBlank()) {
            return;
        }
        Set<String> values = claims.computeIfAbsent(name, ignored -> new LinkedHashSet<>());
        Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .forEach(values::add);
    }

    private static String scalar(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }
}
