package group.esploro.regulus.compliance;

import group.esploro.regulus.identity.Jurisdiction;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Composes multiple {@link ComplianceProfile}s into a single effective
 * configuration. The composite always picks the *stricter* of any conflicting
 * requirements:
 *
 * <ul>
 *   <li>retention windows: the longest wins;</li>
 *   <li>residency: the intersection of allowed regions, where a profile with an
 *       empty allowlist (unrestricted) does not narrow it. If two or more profiles
 *       restrict residency and share no region, the composition is rejected with an
 *       {@link IllegalArgumentException}: an empty intersection would read as
 *       "unrestricted", so it cannot be represented as a {@link ResidencyPolicy};</li>
 *   <li>CMEK / SCC requirements: any profile requiring them flips the flag on;</li>
 *   <li>audit schema: the union of required fields;</li>
 *   <li>immutability: the strongest hint wins
 *       (SIGNED &gt; MONOTONIC &gt; BEST_EFFORT).</li>
 * </ul>
 *
 * <p>The composite is what Regulus plugins / services actually consume —
 * individual profiles are inputs, not runtime configuration.
 */
public final class CompositeComplianceProfile implements ComplianceProfile {

    private final List<ComplianceProfile> profiles;
    private final ResidencyPolicy residency;

    /**
     * @throws IllegalArgumentException if {@code profiles} is empty, or if the profiles
     *         that restrict residency have no allowed region in common
     */
    public CompositeComplianceProfile(List<ComplianceProfile> profiles) {
        if (profiles == null || profiles.isEmpty()) {
            throw new IllegalArgumentException("Composite requires at least one profile");
        }
        this.profiles = List.copyOf(profiles);
        this.residency = composeResidency(this.profiles);
    }

    @Override public String id() {
        return profiles.stream().map(ComplianceProfile::id).reduce((a, b) -> a + "+" + b).orElseThrow();
    }

    @Override public String displayName() {
        return profiles.stream().map(ComplianceProfile::displayName).reduce((a, b) -> a + " + " + b).orElseThrow();
    }

    @Override public Jurisdiction jurisdiction() {
        boolean eu = profiles.stream().anyMatch(p -> p.jurisdiction() == Jurisdiction.EU || p.jurisdiction() == Jurisdiction.EU_UK);
        boolean uk = profiles.stream().anyMatch(p -> p.jurisdiction() == Jurisdiction.UK || p.jurisdiction() == Jurisdiction.EU_UK);
        if (eu && uk) return Jurisdiction.EU_UK;
        return eu ? Jurisdiction.EU : Jurisdiction.UK;
    }

    @Override public String citation() {
        return profiles.stream().map(ComplianceProfile::citation).reduce((a, b) -> a + "; " + b).orElseThrow();
    }

    @Override public Set<ControlBinding> controls() {
        Set<ControlBinding> out = new HashSet<>();
        profiles.forEach(p -> out.addAll(p.controls()));
        return Set.copyOf(out);
    }

    @Override public EventCompactionPolicy retention() {
        Duration full = profiles.stream().map(p -> p.retention().fullEventRetention()).max(Duration::compareTo).orElse(Duration.ZERO);
        Duration summary = profiles.stream().map(p -> p.retention().summaryRetention()).max(Duration::compareTo).orElse(Duration.ZERO);
        boolean erasure = profiles.stream().allMatch(p -> p.retention().erasureSupported());
        return new EventCompactionPolicy(full, summary, erasure);
    }

    /**
     * The intersection of the components' residency allowlists. Components with an empty
     * (unrestricted) allowlist do not narrow it; the result is empty only when every
     * component is unrestricted. Never empty because of disjoint allowlists: such a
     * composition is rejected by the constructor.
     */
    @Override public ResidencyPolicy residency() {
        return residency;
    }

    private static ResidencyPolicy composeResidency(List<ComplianceProfile> profiles) {
        Set<String> intersection = null;
        for (ComplianceProfile p : profiles) {
            Set<String> regions = p.residency().allowedRegions();
            if (regions.isEmpty()) continue;
            if (intersection == null) intersection = new HashSet<>(regions);
            else intersection.retainAll(regions);
        }
        if (intersection != null && intersection.isEmpty()) {
            String detail = profiles.stream()
                    .filter(p -> !p.residency().allowedRegions().isEmpty())
                    .map(p -> p.id() + " allows " + new TreeSet<>(p.residency().allowedRegions()))
                    .collect(Collectors.joining("; "));
            throw new IllegalArgumentException(
                    "Compliance profiles have no residency region in common (" + detail + "). "
                            + "An empty allowlist means unrestricted, so this composition is rejected "
                            + "rather than dropping the residency restriction.");
        }
        Set<String> regions = intersection == null ? Set.of() : Set.copyOf(intersection);
        boolean cmek = profiles.stream().anyMatch(p -> p.residency().requireCmek());
        ResidencyPolicy.CrossBorderTransfer xfer = profiles.stream()
                .map(p -> p.residency().crossBorderTransfer())
                .min((a, b) -> Integer.compare(a.ordinal(), b.ordinal()))
                .orElse(ResidencyPolicy.CrossBorderTransfer.FORBIDDEN);
        return new ResidencyPolicy(regions, cmek, xfer);
    }

    @Override public AuditSchema auditSchema() {
        Set<String> fields = new HashSet<>();
        profiles.forEach(p -> fields.addAll(p.auditSchema().requiredFields()));
        AuditSchema.Immutability immutability = profiles.stream()
                .map(p -> p.auditSchema().immutabilityHint())
                .max((a, b) -> Integer.compare(a.ordinal(), b.ordinal()))
                .orElse(AuditSchema.Immutability.BEST_EFFORT);
        boolean linking = profiles.stream().anyMatch(p -> p.auditSchema().subjectLinking());
        return new AuditSchema(Set.copyOf(fields), immutability, linking);
    }

    public List<ComplianceProfile> components() {
        return profiles;
    }
}
