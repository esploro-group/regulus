package group.esploro.regulus.compliance;

import group.esploro.regulus.compliance.profile.DoraProfile;
import group.esploro.regulus.compliance.profile.EhdsProfile;
import group.esploro.regulus.compliance.profile.EuAiActProfile;
import group.esploro.regulus.compliance.profile.FcaSyscProfile;
import group.esploro.regulus.compliance.profile.GdprProfile;
import group.esploro.regulus.compliance.profile.NhsDsptProfile;
import group.esploro.regulus.compliance.profile.Nis2Profile;
import group.esploro.regulus.compliance.profile.PraSs123Profile;
import group.esploro.regulus.compliance.profile.PraSs221Profile;
import group.esploro.regulus.compliance.profile.UkGdprProfile;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Static catalogue of the ten shipped profiles. Used by the Spring auto-config
 * to resolve {@code regulus.compliance.profiles: [...]} YAML lists and by the
 * Gradle plugin to render the coverage matrix at build time.
 */
public final class ComplianceProfiles {

    private static final Map<String, ComplianceProfile> CATALOGUE = Map.ofEntries(
            Map.entry("eu-ai-act", new EuAiActProfile()),
            Map.entry("gdpr", new GdprProfile()),
            Map.entry("uk-gdpr", new UkGdprProfile()),
            Map.entry("dora", new DoraProfile()),
            Map.entry("nis2", new Nis2Profile()),
            Map.entry("fca-sysc", new FcaSyscProfile()),
            Map.entry("pra-ss1-23", new PraSs123Profile()),
            Map.entry("pra-ss2-21", new PraSs221Profile()),
            Map.entry("nhs-dspt", new NhsDsptProfile()),
            Map.entry("ehds", new EhdsProfile())
    );

    private static final String KNOWN_IDS = new TreeSet<>(CATALOGUE.keySet()).toString();

    private ComplianceProfiles() {}

    public static ComplianceProfile byId(String id) {
        if (id == null) {
            throw new IllegalArgumentException(
                    "Compliance profile id must not be null. Known: " + KNOWN_IDS);
        }
        ComplianceProfile p = CATALOGUE.get(id);
        if (p == null) {
            throw new IllegalArgumentException(
                    "Unknown compliance profile: " + id + ". Known: " + KNOWN_IDS);
        }
        return p;
    }

    /**
     * Composes the named profiles; see {@link CompositeComplianceProfile} for how
     * conflicting requirements are resolved.
     *
     * @throws IllegalArgumentException if an id is unknown, the list is empty, or the
     *         profiles that restrict residency have no allowed region in common
     */
    public static ComplianceProfile compose(List<String> ids) {
        return new CompositeComplianceProfile(ids.stream().map(ComplianceProfiles::byId).toList());
    }

    public static Map<String, ComplianceProfile> all() {
        return CATALOGUE;
    }
}
