package group.esploro.regulus.identity;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What regulators need to know about a {@link Principal} to evaluate a request:
 * which tenant they belong to, which jurisdiction governs the call, which
 * purpose codes and lawful bases they are authorised under, and which roles
 * they hold. {@code extensions} carries adapter-specific custom claims as
 * strings so the trust boundary stays serialisation-friendly (callers
 * encoding structured values must JSON-stringify them).
 */
public record Claims(
        String tenantId,
        Jurisdiction jurisdiction,
        Set<String> purposeCodes,
        Set<String> roles,
        Set<String> lawfulBases,
        Map<String, String> extensions) {

    public Claims {
        Objects.requireNonNull(tenantId, "Claims.tenantId");
        Objects.requireNonNull(jurisdiction, "Claims.jurisdiction");
        purposeCodes = copyOf(purposeCodes, "Claims.purposeCodes");
        roles = copyOf(roles, "Claims.roles");
        lawfulBases = copyOf(lawfulBases, "Claims.lawfulBases");
        extensions = copyOf(extensions);
    }

    /** {@code false} for a null role. */
    public boolean hasRole(String role) {
        return role != null && roles.contains(role);
    }

    /** {@code false} for a null purpose code. */
    public boolean hasPurpose(String purposeCode) {
        return purposeCode != null && purposeCodes.contains(purposeCode);
    }

    private static Set<String> copyOf(Set<String> values, String field) {
        if (values == null) {
            return Set.of();
        }
        for (String value : values) {
            if (value == null) {
                throw new NullPointerException(field + " must not contain null");
            }
        }
        return Set.copyOf(values);
    }

    private static Map<String, String> copyOf(Map<String, String> values) {
        if (values == null) {
            return Map.of();
        }
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getKey() == null) {
                throw new NullPointerException("Claims.extensions must not contain a null key");
            }
            if (entry.getValue() == null) {
                throw new NullPointerException(
                        "Claims.extensions must not contain a null value (key " + entry.getKey() + ")");
            }
        }
        return Map.copyOf(values);
    }
}
