package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.policy.model.PolicyContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests the pure-Java decision engine without going through an ADK callback. */
class DefaultPolicyEngineTest {

    @Test
    void missingPurposeBlockedUnderGdpr() {
        ComplianceProfile gdpr = ComplianceProfiles.byId("gdpr");
        PolicyContext ctx = modelCall(null, "gemini-2.5-flash").build();

        PolicyDecision decision = DefaultPolicyEngine.evaluate(gdpr, ctx);

        assertThat(decision).isInstanceOf(PolicyDecision.Block.class);
        PolicyDecision.Block block = (PolicyDecision.Block) decision;
        assertThat(block.code()).isEqualTo("missing_purpose");
        assertThat(block.clauseCitation()).contains("5(1)(b)");
    }

    @Test
    void validPurposeAllowsUnderGdpr() {
        ComplianceProfile gdpr = ComplianceProfiles.byId("gdpr");
        PolicyContext ctx = modelCall("claims-triage", "gemini-2.5-flash").build();

        PolicyDecision decision = DefaultPolicyEngine.evaluate(gdpr, ctx);

        assertThat(decision).isInstanceOf(PolicyDecision.Allow.class);
    }

    @Test
    void automatedLegalEffectRequiresConfirmationUnderGdpr() {
        ComplianceProfile gdpr = ComplianceProfiles.byId("gdpr");
        PolicyContext ctx = modelCall("credit-decision", "gemini-2.5-pro")
                .attribute("automated_legal_effect", "true")
                .build();

        PolicyDecision decision = DefaultPolicyEngine.evaluate(gdpr, ctx);

        assertThat(decision).isInstanceOf(PolicyDecision.RequireConfirmation.class);
        PolicyDecision.RequireConfirmation rc = (PolicyDecision.RequireConfirmation) decision;
        assertThat(rc.code()).isEqualTo("art_22_safeguard");
    }

    @Test
    void vulnerableCustomerRequiresConfirmationUnderFcaSysc() {
        ComplianceProfile fca = ComplianceProfiles.byId("fca-sysc");
        PolicyContext ctx = modelCall("retail-mortgage-advice", "gemini-2.5-pro")
                .attribute("vulnerable_customer", "true")
                .build();

        PolicyDecision decision = DefaultPolicyEngine.evaluate(fca, ctx);

        assertThat(decision).isInstanceOf(PolicyDecision.RequireConfirmation.class);
        PolicyDecision.RequireConfirmation rc = (PolicyDecision.RequireConfirmation) decision;
        assertThat(rc.code()).isEqualTo("vulnerable_customer");
    }

    @Test
    void automatedLegalEffectOnToolCallIsNotAnArt22Decision() {
        ComplianceProfile gdpr = ComplianceProfiles.byId("gdpr");
        PolicyContext ctx = PolicyContext.builder()
                .purposeCode("credit-decision")
                .attribute(PolicyDecider.TARGET_KIND, "tool")
                .attribute(PolicyDecider.TARGET_ID, "lookup_rates")
                .attribute("automated_legal_effect", "true")
                .build();

        assertThat(DefaultPolicyEngine.evaluate(gdpr, ctx)).isInstanceOf(PolicyDecision.Allow.class);
    }

    private static PolicyContext.Builder modelCall(String purposeCode, String modelId) {
        return PolicyContext.builder()
                .purposeCode(purposeCode)
                .userId("user:1")
                .attribute(PolicyDecider.TARGET_KIND, "model")
                .attribute(PolicyDecider.TARGET_ID, modelId);
    }
}
