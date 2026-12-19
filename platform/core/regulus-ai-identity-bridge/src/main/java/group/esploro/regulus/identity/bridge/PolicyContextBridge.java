package group.esploro.regulus.identity.bridge;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Principal;

import java.util.Objects;
import java.util.TreeSet;

/**
 * Derives the policy-model {@code PolicyContext} from a canonical
 * {@link Identity}. Every adapter populates {@code Identity}; this bridge is
 * the single point where Regulus' identity model meets the policy code paths,
 * including the ADK {@code PolicyDecider}.
 *
 * <p>Fields not present on {@code Identity} (purpose code chosen for *this*
 * call, target of the invocation, etc.) are accepted as explicit arguments —
 * they belong to the request, not the principal.
 */
public final class PolicyContextBridge {

    private PolicyContextBridge() {}

    /**
     * Builds the policy-model {@code PolicyContext} (the long-term home for
     * policy inputs). LEI, lawful basis and consent are taken from
     * {@link Claims} when present; absence is encoded as the field being
     * unset, matching the existing {@code Optional}-based getters.
     */
    public static group.esploro.regulus.policy.model.PolicyContext toPolicyModel(
            Identity identity, String purposeCode, String correlationId) {
        Objects.requireNonNull(identity, "identity");
        Claims claims = identity.claims();
        Principal principal = identity.principal();

        group.esploro.regulus.policy.model.PolicyContext.Builder b =
                group.esploro.regulus.policy.model.PolicyContext.builder()
                        .userId(principal.id())
                        .purposeCode(purposeCode);

        if (correlationId != null) {
            b.correlationId(correlationId);
        }
        // LEI lives in the extensions map per OIDC adapter convention; if a
        // caller wants a strongly-typed slot it can be promoted later.
        String lei = claims.extensions().get("legalEntityIdentifier");
        if (lei != null) {
            b.legalEntityIdentifier(lei);
        }
        if (!claims.lawfulBases().isEmpty()) {
            // Carry the first declared lawful basis as the "active" one; the
            // full set is available to consent/automated-decision guards via
            // the attribute map.
            b.lawfulBasis(claims.lawfulBases().iterator().next());
        }
        if (claims.lawfulBases().contains("consent")) {
            b.consentGranted(true);
        }
        b.attribute("regulus.tenant", claims.tenantId());
        b.attribute("regulus.jurisdiction", claims.jurisdiction().name());
        b.attribute("regulus.principal_type", principal.type().name());
        b.attribute("regulus.lawful_bases", String.join(",", new TreeSet<>(claims.lawfulBases())));
        b.attribute("regulus.roles", String.join(",", new TreeSet<>(claims.roles())));
        b.attribute("regulus.purposes", String.join(",", new TreeSet<>(claims.purposeCodes())));
        b.attribute("regulus.identity.adapter", identity.provenance().adapterId());
        // Adapter-specific claims are exposed under regulus.claims.<name> so a policy rule
        // can match them without colliding with reserved regulus.* fields; unknown values
        // are ignored rather than leaked as "null".
        claims.extensions().forEach((name, value) -> {
            if (name != null && !name.isBlank() && value != null) {
                b.attribute("regulus.claims." + name, value);
            }
        });
        return b.build();
    }
}
