package group.esploro.regulus.policy.language;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The policy-relevant facts of one call, independent of any runtime (ADK, HTTP control plane,
 * CLI fixture). Built from {@code PolicyContext} during evaluation, or directly from a fixture
 * when testing rules offline.
 *
 * @param tenant       caller tenant, or null
 * @param jurisdiction caller jurisdiction, or null
 * @param purposeCode  purpose code of the call, or null
 * @param targetKind   what is invoked: {@code model} or {@code tool}, or null
 * @param targetId     model id or tool name, or null
 * @param claims       identity claims; each name maps to the values the identity holds
 * @param attributes   request attributes as strings
 */
public record PolicyInput(
        String tenant,
        String jurisdiction,
        String purposeCode,
        String targetKind,
        String targetId,
        Map<String, Set<String>> claims,
        Map<String, String> attributes) {

    public PolicyInput {
        claims = copyClaims(claims);
        attributes = copyAttributes(attributes);
    }

    public static Builder builder() {
        return new Builder();
    }

    private static Map<String, Set<String>> copyClaims(Map<String, Set<String>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> copy = new LinkedHashMap<>();
        source.forEach((name, values) -> {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("claim name must not be blank");
            }
            copy.put(name, values == null ? Set.of() : Set.copyOf(values));
        });
        return Map.copyOf(copy);
    }

    private static Map<String, String> copyAttributes(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> copy = new LinkedHashMap<>();
        source.forEach((name, value) -> {
            if (name != null && value != null) {
                copy.put(name, value);
            }
        });
        return Map.copyOf(copy);
    }

    public static final class Builder {
        private String tenant;
        private String jurisdiction;
        private String purposeCode;
        private String targetKind;
        private String targetId;
        private final Map<String, Set<String>> claims = new LinkedHashMap<>();
        private final Map<String, String> attributes = new LinkedHashMap<>();

        public Builder tenant(String v) { this.tenant = v; return this; }
        public Builder jurisdiction(String v) { this.jurisdiction = v; return this; }
        public Builder purposeCode(String v) { this.purposeCode = v; return this; }
        public Builder targetKind(String v) { this.targetKind = v; return this; }
        public Builder targetId(String v) { this.targetId = v; return this; }

        public Builder target(String kind, String id) {
            this.targetKind = kind;
            this.targetId = id;
            return this;
        }

        /** Adds one value to a set-valued identity claim. */
        public Builder claim(String name, String value) {
            if (name == null || name.isBlank() || value == null || value.isBlank()) {
                return this;
            }
            claims.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(value);
            return this;
        }

        public Builder claim(String name, Collection<String> values) {
            if (values != null) {
                values.forEach(v -> claim(name, v));
            }
            return this;
        }

        /** Adds a comma-separated claim value as separate claim values. */
        public Builder claimCsv(String name, String csv) {
            if (csv != null) {
                Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                        .forEach(v -> claim(name, v));
            }
            return this;
        }

        public Builder attribute(String name, String value) {
            if (name != null && value != null) {
                attributes.put(name, value);
            }
            return this;
        }

        public Builder attribute(String name, Object value) {
            return value == null ? this : attribute(name, String.valueOf(value));
        }

        public PolicyInput build() {
            return new PolicyInput(tenant, jurisdiction, purposeCode, targetKind, targetId,
                    new LinkedHashMap<>(claims), new LinkedHashMap<>(attributes));
        }
    }
}
