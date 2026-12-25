package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.adk.plugins.RegulusControlPlane.CheckResult;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.Confirmation;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.KillSwitchChange;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.KillSwitchConfirmRejected;
import group.esploro.regulus.adk.plugins.RegulusControlPlane.Phase;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.language.PolicySets;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void toolCheckPassesArgumentsToNumericPolicyConditions() {
        PolicySet policySet = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: payments
                  version: "1"
                spec:
                  rules:
                    - id: confirm-large-payment
                      clause: "internal payment controls"
                      when:
                        target:
                          kind: tool
                          id: payment
                        args:
                          amount: { gt: 10000 }
                          order:
                            total: { gte: 100 }
                      then:
                        effect: require_confirmation
                        code: large_payment
                        reason: Payments above 10000 need human confirmation.
                """);
        RegulusPlugins.Builder b = RegulusPlugins.builder(UK_GDPR)
                .policy(RegulusPolicyPlugin.withDecider(UK_GDPR, PolicyDecider.fromPolicySet(policySet)));
        RegulusControlPlane p = plane(b);

        CheckResult large = p.check(Phase.TOOL, ok().build(), "payment", List.of(), Confirmation.NONE,
                Map.of("amount", 15000, "order", Map.of("total", 250)));
        assertThat(large.decision().outcome()).isEqualTo(ControlDecision.Outcome.REQUIRE_CONFIRMATION);
        assertThat(large.decision().code()).isEqualTo("large_payment");

        CheckResult otherOrder = p.check(Phase.TOOL, ok().build(), "payment", List.of(), Confirmation.NONE,
                Map.of("amount", 15000, "order", Map.of("total", 50)));
        assertThat(otherOrder.decision().outcome())
                .as("every argument condition must hold")
                .isEqualTo(ControlDecision.Outcome.ALLOW);

        CheckResult invalid = p.check(Phase.TOOL, ok().build(), "payment", List.of(), Confirmation.NONE,
                Map.of("amount", "n/a"));
        assertThat(invalid.decision().outcome()).isEqualTo(ControlDecision.Outcome.BLOCK);
        assertThat(invalid.decision().code()).isEqualTo("numeric_condition_invalid");
        assertThat(invalid.decision().reason()).contains("args.amount");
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
    @Test
    void killSwitchChangesInProcessAreSealedOnTheChain() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR));

        KillSwitchChange activated = p.activateKillSwitch("app:py-app", "alice", "incident", null);
        assertThat(activated.active()).isTrue();
        assertThat(p.check(Phase.RUN, ok().build(), null, List.of(), Confirmation.NONE).decision().code())
                .isEqualTo("kill_switch_active");

        KillSwitchChange requested = p.requestKillSwitchDeactivation("app:py-app", "alice", "fixed", null);
        assertThat(requested.active()).isTrue();
        assertThat(requested.pendingConfirmation()).isTrue();

        assertThatThrownBy(() -> p.confirmKillSwitchDeactivation("app:py-app", "alice", null))
                .isInstanceOf(KillSwitchConfirmRejected.class)
                .satisfies(e -> assertThat(((KillSwitchConfirmRejected) e).audit().event().type())
                        .isEqualTo(AuditEvent.EventType.KILL_SWITCH_CONFIRM_REJECTED));

        KillSwitchChange confirmed = p.confirmKillSwitchDeactivation("app:py-app", "bob", null);
        assertThat(confirmed.active()).isFalse();

        List<SealedAuditEvent> switches = chain.stream()
                .filter(e -> e.event().type().name().startsWith("KILL_SWITCH_")).toList();
        assertThat(switches).extracting(e -> e.event().type()).containsExactly(
                AuditEvent.EventType.KILL_SWITCH_ACTIVATED, AuditEvent.EventType.KILL_SWITCH_DEACTIVATE_REQUESTED,
                AuditEvent.EventType.KILL_SWITCH_CONFIRM_REJECTED, AuditEvent.EventType.KILL_SWITCH_DEACTIVATED);
        assertThat(switches).extracting(e -> e.event().outcome()).containsExactly(
                AuditEvent.Outcome.SUCCESS, AuditEvent.Outcome.PARTIAL,
                AuditEvent.Outcome.BLOCKED, AuditEvent.Outcome.SUCCESS);
        assertThat(switches.get(0).event().details())
                .containsEntry("scope", "app:py-app").containsEntry("operator", "alice")
                .containsEntry("reason", "incident").doesNotContainKey("caller");
        assertThat(List.of(activated.audit(), requested.audit(), confirmed.audit()))
                .containsExactly(switches.get(0), switches.get(1), switches.get(3));
        assertThat(new HashChainAuditChain().verify(chain)).isTrue();
    }

    @Test
    void aStoreThatLiftsAtOnceRecordsTheDeactivationItself() {
        Set<String> active = new HashSet<>();
        KillSwitchStore singleControl = new KillSwitchStore() {
            @Override public boolean isActive(String scope) { return active.contains(scope); }
            @Override public void activate(String scope, String operator, String reason) { active.add(scope); }
            @Override public boolean requestDeactivate(String scope, String operator, String reason) {
                active.remove(scope);
                return true;
            }
            @Override public void confirmDeactivate(String scope, String confirmingOperator) {
                throw new IllegalStateException("nothing pending");
            }
        };
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR)
                .killSwitch(RegulusKillSwitchPlugin.withStore(singleControl)));

        p.activateKillSwitch("global", "alice", "incident", "shared_bearer_token");
        KillSwitchChange lifted = p.requestKillSwitchDeactivation("global", "alice", "fixed", "shared_bearer_token");

        assertThat(lifted.active()).isFalse();
        assertThat(lifted.pendingConfirmation()).isFalse();
        assertThat(lifted.audit().event().type()).isEqualTo(AuditEvent.EventType.KILL_SWITCH_DEACTIVATED);
        assertThat(lifted.audit().event().details()).containsEntry("caller", "shared_bearer_token");
    }

    @Test
    void changingAnUnconfiguredKillSwitchFails() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR).killSwitch(null));

        assertThatThrownBy(() -> p.activateKillSwitch("global", "alice", "incident", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not configured");
        assertThat(chain).isEmpty();
    }

    @Test
    void anOperatorTheHookRefusesChangesNothingAndIsSealedOnTheChain() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR)
                .killSwitchOperators((operator, scope) -> operator.equals("alice")));

        assertThatThrownBy(() -> p.activateKillSwitch("app:py-app", "mallory", "just testing", null))
                .isInstanceOf(RegulusControlPlane.KillSwitchNotAuthorised.class)
                .hasMessageNotContaining("mallory")
                .satisfies(e -> {
                    SealedAuditEvent refusal = ((RegulusControlPlane.KillSwitchNotAuthorised) e).audit();
                    assertThat(refusal.event().type()).isEqualTo(AuditEvent.EventType.KILL_SWITCH_UNAUTHORISED);
                    assertThat(refusal.event().outcome()).isEqualTo(AuditEvent.Outcome.BLOCKED);
                    assertThat(refusal.event().details())
                            .containsEntry("scope", "app:py-app").containsEntry("operator", "mallory");
                    assertThat(chain).contains(refusal);
                });

        assertThat(p.killSwitchStore().isActive("app:py-app")).isFalse();
    }

    @Test
    void aRefusedDeactivationRequestLeavesTheSwitchOnAndNothingPending() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR)
                .killSwitchOperators((operator, scope) -> !operator.equals("mallory")));
        p.activateKillSwitch("app:py-app", "alice", "incident", null);

        assertThatThrownBy(() -> p.requestKillSwitchDeactivation("app:py-app", "mallory", "nothing to see", null))
                .isInstanceOf(RegulusControlPlane.KillSwitchNotAuthorised.class);

        assertThat(p.killSwitchStore().isActive("app:py-app")).isTrue();
        // nothing is pending, so even an allowed second operator has nothing to confirm
        assertThatThrownBy(() -> p.confirmKillSwitchDeactivation("app:py-app", "bob", null))
                .isInstanceOf(KillSwitchConfirmRejected.class);
    }

    @Test
    void aRefusedConfirmationLeavesTheDeactivationPending() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR)
                .killSwitchOperators((operator, scope) -> !operator.equals("mallory")));
        p.activateKillSwitch("app:py-app", "alice", "incident", null);
        p.requestKillSwitchDeactivation("app:py-app", "alice", "fixed", null);

        assertThatThrownBy(() -> p.confirmKillSwitchDeactivation("app:py-app", "mallory", null))
                .isInstanceOf(RegulusControlPlane.KillSwitchNotAuthorised.class);
        assertThat(p.killSwitchStore().isActive("app:py-app")).isTrue();

        assertThat(p.confirmKillSwitchDeactivation("app:py-app", "bob", null).active()).isFalse();
        assertThat(chain.stream().filter(e -> e.event().type() == AuditEvent.EventType.KILL_SWITCH_UNAUTHORISED))
                .hasSize(1);
    }

    @Test
    void theHookSeesTheScopeSoAnOperatorCanBeLimitedToSome() {
        RegulusControlPlane p = plane(RegulusPlugins.builder(UK_GDPR)
                .killSwitchOperators((operator, scope) -> scope.startsWith("app:")));

        assertThat(p.activateKillSwitch("app:py-app", "alice", "incident", null).active()).isTrue();
        assertThatThrownBy(() -> p.activateKillSwitch("team:finance", "alice", "incident", null))
                .isInstanceOf(RegulusControlPlane.KillSwitchNotAuthorised.class);
        assertThat(p.killSwitchStore().isActive("team:finance")).isFalse();
    }

    @Test
    void theOperatorHookCannotBeNull() {
        assertThatThrownBy(() -> RegulusPlugins.builder(UK_GDPR).killSwitchOperators(null))
                .isInstanceOf(NullPointerException.class);
    }
}
