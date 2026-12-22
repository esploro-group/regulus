package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.adk.plugins.RegulusControlPlane.CheckResult;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.Confirmation;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.Phase;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The ADK-free control plane gives the same decisions as the plugins, in the same order. */
class RegulusControlPlaneTest {

    static final ComplianceProfile UK_GDPR = ComplianceProfiles.byId("uk-gdpr");

    final List<SealedAuditEvent> chain = new ArrayList<>();
    final AuditSink capture = new AuditSink() {
        @Override public void emit(Map<String, Object> event) {}
        @Override public void emitSealed(SealedAuditEvent sealed) { chain.add(sealed); }
    };

    RegulusControlPlane plane(RegulusPlugins.Builder b) {
        return b.auditSink(capture).build().controlPlane();
    }

    static CallContext.Builder ok() {
        return CallContext.builder().appName("py-app").agentName("assistant").userId("u1")
                .invocationId("inv-1").purposeCode("account-servicing").region("europe-west2");
    }

    @Test
    void killSwitchHaltsEveryPhaseExceptModelOutput() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));
        p.killSwitchStore().activate("app:py-app", "ops-1", "incident");

        for (Phase phase : List.of(Phase.RUN, Phase.AGENT, Phase.MODEL, Phase.TOOL)) {
            CheckResult r = p.check(phase, ok().build(), "x", List.of(), Confirmation.NONE);
            assertThat(r.decision().outcome()).as(phase.name()).isEqualTo(ControlDecision.Outcome.HALT);
            assertThat(r.audit()).isNotNull();
        }
        assertThat(p.check(Phase.MODEL_OUTPUT, ok().build(), "x", List.of("hi"), Confirmation.NONE)
                .decision().isAllowed()).isTrue();
    }

    @Test
    void modelPhaseRunsExpiryThenPolicyThenModelRiskThenRedaction() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));

        CheckResult expired = p.check(Phase.MODEL,
                ok().identityExpiresAt(Instant.now().minusSeconds(1)).purposeCode(null).build(),
                "gemini-2.5-flash", List.of(), Confirmation.NONE);
        assertThat(expired.decision().code()).as("expiry is checked before policy")
                .isEqualTo("regulus.identity.token_expired");

        CheckResult noPurpose = p.check(Phase.MODEL, ok().purposeCode(null).build(), "gemini-2.5-pro",
                List.of(), Confirmation.NONE);
        assertThat(noPurpose.decision().code()).as("policy is checked before model risk")
                .isEqualTo("missing_purpose");

        CheckResult tooRisky = p.check(Phase.MODEL, ok().build(), "gemini-2.5-pro",
                List.of("AB123456C"), Confirmation.NONE);
        assertThat(tooRisky.decision().code()).isEqualTo("model_tier_exceeded");
        assertThat(tooRisky.texts()).as("a refused prompt is not redacted").containsExactly("AB123456C");

        CheckResult redacted = p.check(Phase.MODEL, ok().build(), "gemini-2.5-flash",
                List.of("NINO AB123456C", "again AB123456C, mail a@b.co"), Confirmation.NONE);
        assertThat(redacted.decision().isAllowed()).isTrue();
        assertThat(redacted.texts()).containsExactly("NINO <NINO_1>", "again <NINO_1>, mail <EMAIL_1>");
        assertThat(redacted.redactions()).containsEntry("NINO", 2).containsEntry("EMAIL", 1);

        assertThat(new HashChainAuditChain().verify(chain)).isTrue();
    }

    @Test
    void residencyIsCheckedOnTheAgentPhase() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));
        CheckResult r = p.check(Phase.AGENT, ok().region("us-central1").build(), "assistant", List.of(),
                Confirmation.NONE);
        assertThat(r.decision().code()).isEqualTo("residency_violation");
        assertThat(r.audit().event().details()).containsEntry("region", "us-central1");
    }

    @Test
    void aToolNeedingConfirmationRunsOnceAHumanConfirms() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));
        CallContext vulnerable = ok().attribute("vulnerable_customer", "true").build();
        RegulusControlPlane fca = plane(RegulusPlugins.builder(ComplianceProfiles.byId("fca-sysc")));

        assertThat(fca.check(Phase.TOOL, vulnerable, "transfer", List.of(), Confirmation.NONE).decision().outcome())
                .isEqualTo(ControlDecision.Outcome.REQUIRE_CONFIRMATION);
        assertThat(fca.check(Phase.TOOL, vulnerable, "transfer", List.of(), Confirmation.CONFIRMED)
                .decision().isAllowed()).isTrue();
        assertThat(fca.check(Phase.TOOL, vulnerable, "transfer", List.of(), Confirmation.DECLINED)
                .decision().outcome()).isEqualTo(ControlDecision.Outcome.BLOCK);
        assertThat(p.check(Phase.TOOL, vulnerable, "transfer", List.of(), Confirmation.NONE).decision().isAllowed())
                .as("uk-gdpr has no vulnerable-customer guard").isTrue();
    }

    @Test
    void modelOutputIsRedacted() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));
        CheckResult r = p.check(Phase.MODEL_OUTPUT, ok().build(), "gemini-2.5-flash",
                List.of("Your sort code is 12-34-56."), Confirmation.NONE);
        assertThat(r.texts()).containsExactly("Your sort code is <SORT_CODE_1>.");
        assertThat(r.audit().event().details()).containsEntry("code", "pii_redacted");
    }
    @Test
    void allowedChecksAreNotAuditedByDefault() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));

        CheckResult result = p.check(Phase.RUN, ok().build(), null, List.of(), Confirmation.NONE);

        assertThat(result.decision().isAllowed()).isTrue();
        assertThat(result.audit()).isNull();
        assertThat(chain).isEmpty();
    }

    @Test
    void allowedChecksAreAuditedWhenEnabled() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR).auditAllows(true));

        CheckResult result = p.check(Phase.RUN, ok().build(), null, List.of(), Confirmation.NONE);

        assertThat(result.decision().isAllowed()).isTrue();
        assertThat(result.audit()).isNotNull();
        assertThat(result.audit().event().type())
                .isEqualTo(group.esploro.regulus.observability.audit.AuditEvent.EventType.ALLOWED);
        assertThat(result.audit().event().outcome())
                .isEqualTo(group.esploro.regulus.observability.audit.AuditEvent.Outcome.SUCCESS);
        assertThat(result.audit().event().details())
                .containsEntry("phase", "run")
                .containsEntry("decision", "allow");
        assertThat(result.audit().event().correlationId()).isEqualTo("inv-1");
        assertThat(chain).hasSize(1);
        assertThat(new HashChainAuditChain().verify(chain)).isTrue();
    }

    @Test
    void allowedAuditPreservesEarlierPrivacyRedactionEvent() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR).auditAllows(true));

        CheckResult result = p.check(Phase.MODEL_OUTPUT, ok().build(), "gemini-2.5-flash",
                List.of("Your sort code is 12-34-56."), Confirmation.NONE);

        assertThat(result.texts()).containsExactly("Your sort code is <SORT_CODE_1>.");
        assertThat(chain).hasSize(2);
        assertThat(chain.get(0).event().type())
                .isEqualTo(group.esploro.regulus.observability.audit.AuditEvent.EventType.PRIVACY_REDACTION);
        assertThat(chain.get(1).event().type())
                .isEqualTo(group.esploro.regulus.observability.audit.AuditEvent.EventType.ALLOWED);
        assertThat(result.audit()).isEqualTo(chain.get(1));
        assertThat(new HashChainAuditChain().verify(chain)).isTrue();
    }
}
