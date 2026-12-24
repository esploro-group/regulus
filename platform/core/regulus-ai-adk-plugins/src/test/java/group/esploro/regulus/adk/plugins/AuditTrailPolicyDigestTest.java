package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The optional {@code policy_digest} on audited decisions (#259). */
class AuditTrailPolicyDigestTest {

    private static final String DIGEST = "a".repeat(64);

    private static ControlDecision block() {
        return ControlDecision.block("regulus-policy", "blocked", "Not allowed", "Clause 1");
    }

    @Test
    void aDecisionCarriesTheDigestNextToTheProfile() {
        AuditTrail trail = new AuditTrail(event -> { }, DIGEST);

        var sealed = trail.recordDecision("uk-gdpr", null, "tool", "wire_transfer", block(), Map.of());

        assertThat(sealed.event().details())
                .containsEntry("profile", "uk-gdpr")
                .containsEntry("policy_digest", DIGEST);
        assertThat(trail.policyDigest()).isEqualTo(DIGEST);
    }

    @Test
    void eventsWithTheDigestStillVerify() {
        AuditTrail trail = new AuditTrail(event -> { }, DIGEST);
        var first = trail.recordDecision("uk-gdpr", null, "tool", "wire_transfer", block(), Map.of());
        var second = trail.recordDecision("uk-gdpr", null, "model", "gpt", block(), Map.of());

        assertThat(trail.verify(List.of(first, second))).isTrue();
    }

    @Test
    void withoutADigestNothingIsAdded() {
        AuditTrail trail = new AuditTrail(event -> { });

        var sealed = trail.recordDecision("uk-gdpr", null, "tool", "wire_transfer", block(), Map.of());

        assertThat(sealed.event().details()).containsEntry("profile", "uk-gdpr").doesNotContainKey("policy_digest");
        assertThat(trail.policyDigest()).isNull();
    }

    @Test
    void thePluginsBuilderPassesTheDigestToTheAuditTrail() {
        List<SealedAuditEvent> events = new ArrayList<>();
        RegulusPlugins plugins = RegulusPlugins.builder(ComplianceProfiles.byId("uk-gdpr"))
                .auditSink(new AuditSink() {
                    @Override public void emit(Map<String, Object> event) { }
                    @Override public void emitSealed(SealedAuditEvent sealed) { events.add(sealed); }
                })
                .policyDigest(DIGEST)
                .build();

        assertThat(plugins.audit().trail().policyDigest()).isEqualTo(DIGEST);
        plugins.audit().trail().recordDecision("uk-gdpr", null, "tool", "wire_transfer", block(), Map.of());
        assertThat(events).singleElement()
                .satisfies(e -> assertThat(e.event().details()).containsEntry("policy_digest", DIGEST));
    }

    @Test
    void aDigestCannotBeSetOverAnAuditPluginThatWasPassedIn() {
        ComplianceProfile profile = ComplianceProfiles.byId("uk-gdpr");
        RegulusAuditPlugin audit = RegulusAuditPlugin.forProfile(profile).toSink(event -> { }).build();

        assertThatThrownBy(() -> RegulusPlugins.builder(profile).audit(audit).policyDigest(DIGEST).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("audit(...)");
    }

    @Test
    void aDigestCannotBeSetOverASharedTrail() {
        ComplianceProfile profile = ComplianceProfiles.byId("uk-gdpr");
        AuditTrail shared = new AuditTrail(event -> { });

        assertThatThrownBy(() -> RegulusAuditPlugin.forProfile(profile).trail(shared).policyDigest(DIGEST).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("new AuditTrail(sink, policyDigest)");
    }
}
