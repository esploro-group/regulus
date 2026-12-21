package group.esploro.regulus.adk.plugins.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.adk.events.Event;
import com.google.genai.types.FunctionResponse;
import group.esploro.regulus.adk.plugins.AuditSink;
import group.esploro.regulus.adk.plugins.ModelRegistry;
import group.esploro.regulus.adk.plugins.PolicyDecision;
import group.esploro.regulus.adk.plugins.PolicyDecider;
import group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin;
import group.esploro.regulus.adk.plugins.RegulusKillSwitchPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin.Tier;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.adk.plugins.RegulusPolicyPlugin;
import group.esploro.regulus.adk.plugins.RegulusState;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static group.esploro.regulus.adk.plugins.runner.ScriptedLlm.callTool;
import static group.esploro.regulus.adk.plugins.runner.ScriptedLlm.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Each Regulus control, registered with a real ADK {@code InMemoryRunner} and an offline scripted
 * model, changes what the agent does. No API keys and no network.
 */
class RegulusControlsInRunnerTest {

    static final ComplianceProfile UK_GDPR = ComplianceProfiles.byId("uk-gdpr");

    /** A session that satisfies every default control: purpose code set, UK region. */
    static Map<String, Object> okState() {
        Map<String, Object> s = new HashMap<>();
        s.put(RegulusState.PURPOSE_CODE, "account-servicing");
        s.put(RegulusState.REGION, "europe-west2");
        return s;
    }

    static Optional<Map<String, Object>> toolResponse(List<Event> events, String tool) {
        for (Event e : events) {
            for (FunctionResponse r : e.functionResponses()) {
                if (tool.equals(r.name().orElse(null))) return r.response();
            }
        }
        return Optional.empty();
    }

    @Test
    void pluginsAreRegisteredInTheDocumentedOrder() {
        AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash"), RegulusPlugins.builder(UK_GDPR));
        assertThat(f.runner.pluginManager().getPlugins()).extracting(p -> p.getName())
                .containsExactlyElementsOf(RegulusPlugins.ORDER);
    }

    @Nested
    class Policy {

        @Test
        void aPolicyDenyBlocksTheToolAndTheToolBodyNeverRuns() {
            PolicyDecider denyTransfers = ctx -> "transferFunds".equals(ctx.getAttributes().get(PolicyDecider.TARGET_ID))
                    ? new PolicyDecision.Block("tool_denied", "Transfers need a dealer mandate", "FCA SYSC 6.1.1R")
                    : PolicyDecision.ALLOW;
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash",
                            callTool("transferFunds", Map.of("amount", 100)),
                            text("I could not make that transfer.")),
                    RegulusPlugins.builder(UK_GDPR).policy(RegulusPolicyPlugin.withDecider(UK_GDPR, denyTransfers)));

            List<Event> events = f.run("Send 100 to my landlord", okState());

            assertThat(f.tools.transfers.get()).as("tool body ran").isZero();
            Map<String, Object> response = toolResponse(events, "transferFunds").orElseThrow();
            assertThat(response).containsKey("regulus");
            assertThat(response.get("error").toString()).contains("tool_denied").contains("FCA SYSC 6.1.1R");
            assertThat(f.auditWhere("code", "tool_denied")).singleElement().satisfies(e -> {
                assertThat(e.get("outcome")).isEqualTo("BLOCKED");
                assertThat(e.get("resource")).isEqualTo("transferFunds");
            });
            assertThat(f.auditWhere("operation", "tool.call")).as("a refused call is not logged as executed").isEmpty();
        }

        @Test
        void aMissingPurposeCodeBlocksTheModelCallUnderUkGdpr() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hello")),
                    RegulusPlugins.builder(UK_GDPR));
            Map<String, Object> state = okState();
            state.remove(RegulusState.PURPOSE_CODE);

            List<Event> events = f.run("What is my balance?", state);

            assertThat(f.model.requests()).as("requests that reached the model").isEmpty();
            assertThat(AgentFixture.text(events)).contains("missing_purpose").contains("UK GDPR Art. 5(1)(b)");
            assertThat(f.auditWhere("code", "missing_purpose")).hasSize(1);
        }

        @Test
        void aRequiredConfirmationAsksForAToolConfirmationInsteadOfRunningTheTool() {
            PolicyDecider needsHuman = ctx -> "tool".equals(ctx.getAttributes().get(PolicyDecider.TARGET_KIND))
                    ? new PolicyDecision.RequireConfirmation("vulnerable_customer", "Enhanced HITL required")
                    : PolicyDecision.ALLOW;
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash", callTool("transferFunds", Map.of("amount", 5)), text("ok")),
                    RegulusPlugins.builder(UK_GDPR).policy(RegulusPolicyPlugin.withDecider(UK_GDPR, needsHuman)));

            List<Event> events = f.run("Send 5", okState());

            assertThat(f.tools.transfers.get()).isZero();
            assertThat(events).anySatisfy(e ->
                    assertThat(e.actions().requestedToolConfirmations()).isNotEmpty());
            assertThat(f.auditWhere("decision", "require_confirmation")).hasSize(1);
        }
    }

    @Nested
    class Privacy {

        @Test
        void piiIsRedactedBeforeTheModelSeesItAndInTheModelsReply() {
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash", text("Noted: your NINO is AB123456C.")),
                    RegulusPlugins.builder(UK_GDPR));

            List<Event> events = f.run("My NINO is AB123456C and my email is jane.doe@example.com", okState());

            String sent = f.model.everythingSent();
            assertThat(sent).contains("<NINO_1>").contains("<EMAIL_1>")
                    .doesNotContain("AB123456C").doesNotContain("jane.doe@example.com");
            assertThat(AgentFixture.text(events)).contains("Noted: your NINO is <NINO_1>.")
                    .doesNotContain("AB123456C");
            assertThat(f.auditWhere("code", "pii_redacted")).hasSize(2);
            assertThat(f.auditMaps.toString()).as("audit records counts, never the PII")
                    .doesNotContain("AB123456C").doesNotContain("jane.doe@example.com");
        }

        @Test
        void piiInAToolResultIsRedactedBeforeItGoesBackToTheModel() {
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash",
                            callTool("lookupCustomer", Map.of("customerId", "cust-9")),
                            text("I found the customer.")),
                    RegulusPlugins.builder(UK_GDPR));

            List<Event> events = f.run("Look up customer cust-9", okState());

            assertThat(f.model.requests()).hasSize(2);
            String sent = f.model.everythingSent();
            assertThat(sent).contains("<NINO_1>").contains("<EMAIL_1>")
                    .doesNotContain("AB123456C").doesNotContain("jo@example.com");
            assertThat(sent).as("non-PII in the tool result is untouched").contains("mail <EMAIL_1>");

            // The tool got its real argument, and its own result (kept in the session) is unchanged.
            assertThat(f.tools.lookups).containsExactly("cust-9");
            Map<String, Object> response = toolResponse(events, "lookupCustomer").orElseThrow();
            assertThat(response).containsEntry("nino", "AB123456C");
            assertThat(response.get("notes").toString()).contains("jo@example.com");

            assertThat(f.auditWhere("code", "pii_redacted")).singleElement().satisfies(e -> {
                assertThat(e.get("operation")).isEqualTo("decision.model");
                Map<?, ?> d = (Map<?, ?>) e.get("details");
                @SuppressWarnings("unchecked")
                Map<String, Object> redactions = (Map<String, Object>) d.get("redactions");
                assertThat(redactions).containsEntry("NINO", 1).containsEntry("EMAIL", 1);
            });
            assertThat(f.auditMaps.toString()).as("audit records counts, never the PII")
                    .doesNotContain("AB123456C").doesNotContain("jo@example.com");
        }
    }

    @Nested
    class Audit {

        @Test
        void everyStepIsRecordedOnAVerifiableHashChain(@TempDir Path dir) throws Exception {
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash",
                            callTool("getBalance", Map.of("account", "current")),
                            text("Your balance is 1200.")),
                    RegulusPlugins.builder(UK_GDPR));

            f.run("What is my balance?", okState());

            List<SealedAuditEvent> chain = new ArrayList<>(f.audit);
            assertThat(chain).extracting(s -> s.event().operation())
                    .containsExactly("agent.start", "model.call", "tool.call", "model.call");
            for (int i = 0; i < chain.size(); i++) {
                assertThat(chain.get(i).chainIndex()).isEqualTo(i);
                String expectedPrev = i == 0 ? HashChainAuditChain.GENESIS_HASH : chain.get(i - 1).eventHash();
                assertThat(chain.get(i).previousEventHash()).isEqualTo(expectedPrev);
            }
            assertThat(new HashChainAuditChain().verify(chain)).isTrue();

            // Same chain through the JSON-lines sink, read back the way `regulus audit verify` reads it.
            Path file = dir.resolve("audit.jsonl");
            AuditSink jsonl = AuditSink.jsonl(file);
            chain.forEach(jsonl::emitSealed);
            ObjectMapper mapper = JsonMapper.builder().addModule(new JavaTimeModule()).addModule(new Jdk8Module()).build();
            List<SealedAuditEvent> readBack = new ArrayList<>();
            for (String line : Files.readAllLines(file)) readBack.add(mapper.readValue(line, SealedAuditEvent.class));
            assertThat(new HashChainAuditChain().verify(readBack)).isTrue();

            // Tampering with one event breaks verification.
            SealedAuditEvent second = readBack.get(1);
            AuditEvent e = second.event();
            AuditEvent edited = new AuditEvent(e.eventId(), e.type(), e.timestamp(), e.correlationId(), "someone-else",
                    e.agentId(), e.operation(), e.resource(), e.outcome(), e.message(), e.details(), e.metadata());
            readBack.set(1, new SealedAuditEvent(edited, second.chainIndex(), second.previousEventHash(),
                    second.eventHash(), second.signature(), second.keyId()));
            assertThat(new HashChainAuditChain().verify(readBack)).isFalse();
        }

        @Test
        void aBlockedCallIsAuditedEvenThoughLaterPluginsNeverSeeIt() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR));
            f.regulus.killSwitch().store().activate(RegulusKillSwitchPlugin.GLOBAL_SCOPE, "ops-1", "incident");

            f.run("hello", okState());

            assertThat(f.audit).singleElement().satisfies(s -> {
                assertThat(s.event().outcome()).isEqualTo(AuditEvent.Outcome.BLOCKED);
                assertThat(s.event().details()).containsEntry("control", RegulusKillSwitchPlugin.NAME);
            });
        }
    }

    @Nested
    class KillSwitch {

        @Test
        void anActiveKillSwitchStopsTheRunBeforeTheAgentStarts() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR));
            f.regulus.killSwitch().store().activate("agent:assistant", "ops-1", "suspected mis-selling");

            List<Event> events = f.run("hello", okState());

            assertThat(f.model.requests()).isEmpty();
            assertThat(AgentFixture.text(events)).contains("kill_switch_active").contains("agent:assistant");
            assertThat(f.auditWhere("decision", "halt")).hasSize(1);
        }

        @Test
        void aKillSwitchFlippedMidRunStopsTheNextModelCall() {
            AgentFixture f = new AgentFixture(
                    new ScriptedLlm("gemini-2.5-flash",
                            callTool("getBalance", Map.of("account", "current")),
                            text("Your balance is 1200.")),
                    RegulusPlugins.builder(UK_GDPR));
            f.tools.onBalance = () -> f.regulus.killSwitch().store()
                    .activate(RegulusKillSwitchPlugin.GLOBAL_SCOPE, "ops-2", "halt now");

            List<Event> events = f.run("What is my balance?", okState());

            assertThat(f.tools.balances.get()).isEqualTo(1);
            assertThat(f.model.requests()).as("only the first model call happened").hasSize(1);
            assertThat(AgentFixture.text(events)).contains("kill_switch_active").doesNotContain("1200.");
        }

        @Test
        void deactivationNeedsASecondOperator() {
            var store = RegulusKillSwitchPlugin.dualControl().store();
            store.activate("global", "ops-1", "incident");
            assertThat(store.requestDeactivate("global", "ops-1", "resolved")).isFalse();
            assertThatThrownBy(() -> store.confirmDeactivate("global", "ops-1")).isInstanceOf(IllegalStateException.class);
            store.confirmDeactivate("global", "ops-2");
            assertThat(store.isActive("global")).isFalse();
        }
    }

    @Nested
    class ModelRisk {

        @Test
        void anUnregisteredModelIsRefusedAndTheRefusalIsRecorded() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("acme-internal-llm", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).modelRisk(RegulusModelRiskPlugin.tier(Tier.STANDARD)));

            List<Event> events = f.run("hello", okState());

            // Fail closed: an unknown model must not run, even under the most permissive ceiling.
            assertThat(f.model.requests()).isEmpty();
            assertThat(AgentFixture.text(events)).contains("model_unregistered");
            assertThat(f.auditWhere("code", "model_unregistered")).singleElement().satisfies(e -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> d = (Map<String, Object>) e.get("details");
                assertThat(d).containsEntry("model", "acme-internal-llm")
                        .containsEntry("model_tier", "EXPERIMENTAL")
                        .containsEntry("model_registered", false)
                        .containsEntry("tenant_tier", "STANDARD");
            });
        }

        @Test
        void aModelAboveTheTenantCeilingIsRefused() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-pro", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).modelRisk(RegulusModelRiskPlugin.tier(Tier.STANDARD)));

            List<Event> events = f.run("hello", okState());

            assertThat(f.model.requests()).isEmpty();
            assertThat(AgentFixture.text(events)).contains("model_tier_exceeded").contains("REGULATED");
        }

        @Test
        void aRegisteredModelWithinTheCeilingRunsWithoutAnExtraEvent() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("internal-scorer", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).modelRisk(RegulusModelRiskPlugin.tier(Tier.REGULATED,
                            ModelRegistry.of(Map.of("internal-scorer", Tier.REGULATED)))));

            f.run("hello", okState());

            assertThat(f.model.requests()).hasSize(1);
            assertThat(f.auditWhere("control", RegulusModelRiskPlugin.NAME)).isEmpty();
        }
    }

    @Nested
    class Residency {

        @Test
        void aCallRoutedOutsideTheAllowlistIsRefused() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).residency(RegulusDataResidencyPlugin.allow("europe-west2")));
            Map<String, Object> state = okState();
            state.put(RegulusState.REGION, "us-central1");

            List<Event> events = f.run("hello", state);

            assertThat(f.model.requests()).isEmpty();
            assertThat(AgentFixture.text(events)).contains("residency_violation").contains("us-central1");
            assertThat(f.auditWhere("code", "residency_violation")).singleElement()
                    .satisfies(e -> assertThat(((Map<?, ?>) e.get("details")).get("region")).isEqualTo("us-central1"));
        }

        @Test
        void anUnknownRegionFailsClosedAndTheDeploymentRegionIsTheFallback() {
            Map<String, Object> noRegion = okState();
            noRegion.remove(RegulusState.REGION);

            AgentFixture unknown = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).residency(RegulusDataResidencyPlugin.allow("europe-west2")));
            assertThat(AgentFixture.text(unknown.run("hello", noRegion))).contains("residency_region_unknown");
            assertThat(unknown.model.requests()).isEmpty();

            AgentFixture deployed = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR).residency(
                            RegulusDataResidencyPlugin.allow("europe-west2").withDeploymentRegion("europe-west2")));
            deployed.run("hello", noRegion);
            assertThat(deployed.model.requests()).hasSize(1);
        }

        @Test
        void aDeploymentRegionOutsideTheAllowlistFailsAtStartup() {
            assertThatThrownBy(() -> RegulusDataResidencyPlugin.allow("europe-west2").withDeploymentRegion("us-east1"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("us-east1");
        }
    }

    @Nested
    class IdentityExpiry {

        @Test
        void anExpiredCallerTokenBlocksTheModelCall() {
            AgentFixture f = new AgentFixture(new ScriptedLlm("gemini-2.5-flash", text("hi")),
                    RegulusPlugins.builder(UK_GDPR));
            Map<String, Object> state = okState();
            state.put(RegulusState.IDENTITY_EXPIRES_AT, Instant.now().minusSeconds(60).toString());

            List<Event> events = f.run("hello", state);

            assertThat(f.model.requests()).isEmpty();
            assertThat(AgentFixture.text(events)).contains("regulus.identity.token_expired");
        }
    }
}
