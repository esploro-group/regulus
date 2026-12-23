package group.esploro.regulus.compliance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Residency composition: allowlists intersect, an empty allowlist means unrestricted,
 * and restricted profiles with no region in common cannot be composed.
 */
class CompositeResidencyTest {

    @Test
    void overlappingAllowlistsIntersect() {
        ComplianceProfile composite = new CompositeComplianceProfile(List.of(
                profile("a", Set.of("r1", "r2", "r3")),
                profile("b", Set.of("r2", "r3", "r4"))));

        assertThat(composite.residency().allowedRegions()).containsExactlyInAnyOrder("r2", "r3");
    }

    @Test
    void disjointAllowlistsAreRejected() {
        List<ComplianceProfile> profiles = List.of(
                profile("a", Set.of("r1", "r2")),
                profile("b", Set.of("r3")));

        assertThatThrownBy(() -> new CompositeComplianceProfile(profiles))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no residency region in common")
                .hasMessageContaining("a allows [r1, r2]")
                .hasMessageContaining("b allows [r3]");
    }

    @Test
    void disjointAcrossThreeProfilesIsRejectedEvenIfEachPairOverlaps() {
        List<ComplianceProfile> profiles = List.of(
                profile("a", Set.of("r1", "r2")),
                profile("b", Set.of("r2", "r3")),
                profile("c", Set.of("r3", "r1")));

        assertThatThrownBy(() -> new CompositeComplianceProfile(profiles))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no residency region in common");
    }

    @Test
    void disjointAllowlistsAreRejectedWhenAnUnrestrictedProfileIsAlsoPresent() {
        List<ComplianceProfile> profiles = List.of(
                profile("open", Set.of()),
                profile("a", Set.of("r1")),
                profile("b", Set.of("r2")));

        assertThatThrownBy(() -> new CompositeComplianceProfile(profiles))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unrestrictedPlusRestrictedKeepsTheRestriction() {
        ComplianceProfile composite = new CompositeComplianceProfile(List.of(
                profile("open", Set.of()),
                profile("a", Set.of("r1", "r2"))));

        assertThat(composite.residency().allowedRegions()).containsExactlyInAnyOrder("r1", "r2");
    }

    @Test
    void restrictedPlusUnrestrictedKeepsTheRestrictionInEitherOrder() {
        ComplianceProfile composite = new CompositeComplianceProfile(List.of(
                profile("a", Set.of("r1")),
                profile("open", Set.of())));

        assertThat(composite.residency().allowedRegions()).containsExactly("r1");
    }

    @Test
    void allUnrestrictedStaysUnrestricted() {
        ComplianceProfile composite = new CompositeComplianceProfile(List.of(
                profile("open1", Set.of()),
                profile("open2", Set.of())));

        assertThat(composite.residency().allowedRegions()).isEmpty();
    }

    @Test
    void shippedUnrestrictedPlusRestrictedKeepsTheRestriction() {
        // eu-ai-act has no residency allowlist; uk-gdpr restricts to europe-west2.
        ComplianceProfile composite = ComplianceProfiles.compose(List.of("eu-ai-act", "uk-gdpr"));

        assertThat(composite.residency().allowedRegions()).containsExactly("europe-west2");
    }

    @Test
    void disjointWithAShippedProfileIsRejected() {
        ComplianceProfile restrictedElsewhere = profile("elsewhere", Set.of("us-central1"));

        assertThatThrownBy(() -> new CompositeComplianceProfile(
                List.of(ComplianceProfiles.byId("uk-gdpr"), restrictedElsewhere)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("uk-gdpr allows [europe-west2]");
    }

    @ParameterizedTest
    @MethodSource("shippedProfileIds")
    void eachShippedProfileAloneIsUnchanged(String id) {
        ComplianceProfile shipped = ComplianceProfiles.byId(id);

        ResidencyPolicy composed = new CompositeComplianceProfile(List.of(shipped)).residency();

        assertThat(composed).isEqualTo(shipped.residency());
    }

    @Test
    void allTenShippedProfilesComposeTogether() {
        List<String> ids = new ArrayList<>(ComplianceProfiles.all().keySet());
        assertThat(ids).hasSize(10);

        ComplianceProfile composite = ComplianceProfiles.compose(ids);

        // Every restricted shipped profile includes europe-west2.
        assertThat(composite.residency().allowedRegions()).containsExactly("europe-west2");
    }

    @Test
    void everyPairOfShippedProfilesComposes() {
        List<String> ids = new ArrayList<>(ComplianceProfiles.all().keySet());
        for (String a : ids) {
            for (String b : ids) {
                assertThat(ComplianceProfiles.compose(List.of(a, b)).residency()).isNotNull();
            }
        }
    }

    static Stream<String> shippedProfileIds() {
        return ComplianceProfiles.all().keySet().stream().sorted();
    }

    /** A test profile with the given id and residency allowlist; every other method answers like gdpr. */
    private static ComplianceProfile profile(String id, Set<String> regions) {
        ComplianceProfile base = ComplianceProfiles.byId("gdpr");
        ResidencyPolicy residency =
                new ResidencyPolicy(regions, false, ResidencyPolicy.CrossBorderTransfer.ALLOWED_WITH_SCC);
        return (ComplianceProfile) Proxy.newProxyInstance(
                ComplianceProfile.class.getClassLoader(),
                new Class<?>[] {ComplianceProfile.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "id" -> id;
                    case "residency" -> residency;
                    default -> method.invoke(base, args);
                });
    }
}
