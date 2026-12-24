package group.esploro.regulus.compliance;

import group.esploro.regulus.compliance.ResidencyPolicy.CrossBorderTransfer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ResidencyPolicy} holds its own unmodifiable copy of the allowed regions.
 */
class ResidencyPolicyTest {

    @Test
    void changingTheSourceSetAfterConstructionHasNoEffect() {
        Set<String> source = new HashSet<>(Set.of("europe-west2", "europe-west1"));
        ResidencyPolicy policy = new ResidencyPolicy(source, true, CrossBorderTransfer.FORBIDDEN);

        source.clear();
        source.add("us-central1");

        assertThat(policy.allowedRegions()).containsExactlyInAnyOrder("europe-west2", "europe-west1");
    }

    @Test
    void allowedRegionsCannotBeModifiedThroughTheAccessor() {
        ResidencyPolicy policy = new ResidencyPolicy(new HashSet<>(Set.of("europe-west2")), false,
                CrossBorderTransfer.FORBIDDEN);

        assertThatThrownBy(() -> policy.allowedRegions().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> policy.allowedRegions().add("us-central1"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(policy.allowedRegions()).containsExactly("europe-west2");
    }

    @Test
    void nullAllowedRegionsIsRejected() {
        assertThatThrownBy(() -> new ResidencyPolicy(null, false, CrossBorderTransfer.FORBIDDEN))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("allowedRegions");
    }

    @Test
    void aNullRegionIsRejected() {
        Set<String> withNull = new HashSet<>(Arrays.asList("europe-west2", null));

        assertThatThrownBy(() -> new ResidencyPolicy(withNull, false, CrossBorderTransfer.FORBIDDEN))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void nullCrossBorderTransferIsRejected() {
        assertThatThrownBy(() -> new ResidencyPolicy(Set.of("europe-west2"), false, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("crossBorderTransfer");
    }

    @Test
    void compositeResidencyCannotBeWidenedThroughTheAccessor() {
        ComplianceProfile composite = ComplianceProfiles.compose(List.of("uk-gdpr", "fca-sysc"));
        Set<String> regions = composite.residency().allowedRegions();
        assertThat(regions).isNotEmpty();

        assertThatThrownBy(regions::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThat(composite.residency().allowedRegions()).isNotEmpty();
    }

    @Test
    void unconstrainedIsEmpty() {
        assertThat(ResidencyPolicy.unconstrained().allowedRegions()).isEmpty();
    }
}
