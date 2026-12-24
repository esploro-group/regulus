package group.esploro.regulus.compliance;

import java.util.Objects;
import java.util.Set;

/**
 * Allowlist of cloud regions on which an agent's session / memory / artifact
 * services and model endpoints may run.
 *
 * <p>Region strings use the provider's native naming, e.g. {@code "europe-west2"}
 * for GCP London. {@code RegulusDataResidencyPlugin} validates wired services
 * against this allowlist at startup and refuses {@code App} activation if any
 * service is outside it (fail-closed).
 *
 * <p>An empty {@code allowedRegions} set means residency is unrestricted (any region
 * is accepted). {@link CompositeComplianceProfile} therefore rejects a composition whose
 * restricted profiles share no region, instead of producing an empty set.
 *
 * <p>The constructor copies {@code allowedRegions} into an unmodifiable set, so changing the
 * set passed in afterwards has no effect, and {@link #allowedRegions()} cannot be modified.
 *
 * @param allowedRegions       set of acceptable region identifiers; empty means unrestricted.
 *                             Must not be null or contain null.
 * @param requireCmek          true if customer-managed encryption keys are mandatory.
 * @param crossBorderTransfer  policy describing whether transfer outside
 *                             {@code allowedRegions} is permissible (e.g. with
 *                             SCCs under GDPR Art. 46).
 */
public record ResidencyPolicy(
        Set<String> allowedRegions,
        boolean requireCmek,
        CrossBorderTransfer crossBorderTransfer) {

    public ResidencyPolicy {
        Objects.requireNonNull(allowedRegions, "allowedRegions");
        Objects.requireNonNull(crossBorderTransfer, "crossBorderTransfer");
        allowedRegions = Set.copyOf(allowedRegions);
    }

    public enum CrossBorderTransfer {
        FORBIDDEN,
        ALLOWED_WITH_SCC,
        ALLOWED_WITH_ADEQUACY_DECISION
    }

    public static ResidencyPolicy unconstrained() {
        return new ResidencyPolicy(Set.of(), false, CrossBorderTransfer.ALLOWED_WITH_SCC);
    }
}
