package group.esploro.regulus.policy.language;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShippedPoliciesTest {

    @Test
    void templateParsesAndContainsTheThreeBuiltInMechanisms() {
        PolicySet template = ShippedPolicies.template();

        assertThat(template.id()).isEqualTo("regulus-builtin");
        assertThat(template.version()).isEqualTo("1.0.0");
        assertThat(template.rules()).extracting(PolicyRule::mechanism)
                .containsExactly("purpose-binding", "automated-decisions-safeguards", "vulnerable-customer-handling");
    }

    @Test
    void bindingKeepsOnlyMechanismsTheProfileBindsAndSubstitutesClauseAndProfile() {
        Map<String, String> clauses = new LinkedHashMap<>();
        clauses.put("purpose-binding", "Art. 5(1)(b)");
        clauses.put("automated-decisions-safeguards", "Art. 22");

        PolicySet bound = ShippedPolicies.bind(clauses, "GDPR");

        assertThat(bound.rules()).extracting(PolicyRule::id)
                .containsExactly("builtin-purpose-binding", "builtin-automated-decisions-safeguards");
        PolicyRule purpose = bound.rules().get(0);
        assertThat(purpose.clause()).isEqualTo("Art. 5(1)(b)");
        assertThat(purpose.then().reason()).isEqualTo("Purpose code is required under GDPR");

        PolicyRule art22 = bound.rules().get(1);
        assertThat(art22.clause()).isEqualTo("Art. 22");
        assertThat(art22.then().reason())
                .isEqualTo("Automated decision with legal effect requires human intervention (Art. 22)");

        PolicyEvaluation blocked = PolicyEvaluator.evaluate(bound, PolicyInput.builder().build());
        assertThat(blocked.effect()).isEqualTo(Effect.BLOCK);
        assertThat(blocked.code()).isEqualTo("missing_purpose");
        assertThat(blocked.ruleId()).isEqualTo("builtin-purpose-binding");
        assertThat(blocked.clause()).isEqualTo("Art. 5(1)(b)");

        PolicyEvaluation confirmed = PolicyEvaluator.evaluate(bound, PolicyInput.builder()
                .purposeCode("credit-decision")
                .target("model", "gemini-2.5-pro")
                .attribute("automated_legal_effect", "true")
                .build());
        assertThat(confirmed.effect()).isEqualTo(Effect.REQUIRE_CONFIRMATION);
        assertThat(confirmed.code()).isEqualTo("art_22_safeguard");
        assertThat(confirmed.clause()).isEqualTo("Art. 22");
    }

    @Test
    void vulnerableCustomerRuleNeedsNoLegalEffectAndConfirmsToolsToo() {
        PolicySet bound = ShippedPolicies.bind(Map.of("vulnerable-customer-handling", "FG22/5 §4"),
                "FCA SYSC + Consumer Duty");

        PolicyEvaluation tool = PolicyEvaluator.evaluate(bound, PolicyInput.builder()
                .purposeCode("retail-mortgage-advice")
                .target("tool", "execute_transfer")
                .attribute("vulnerable_customer", "true")
                .build());

        assertThat(bound.rules()).extracting(PolicyRule::id).containsExactly("builtin-vulnerable-customer-handling");
        assertThat(tool.effect()).isEqualTo(Effect.REQUIRE_CONFIRMATION);
        assertThat(tool.code()).isEqualTo("vulnerable_customer");
        assertThat(tool.clause()).isEqualTo("FG22/5 §4");
        assertThat(tool.reason())
                .isEqualTo("Enhanced HITL required for vulnerable customer interactions (FG22/5 §4)");
    }

    @Test
    void profileWithoutAnyBuiltInMechanismBindsToAnEmptyAllowAllPolicy() {
        PolicySet bound = ShippedPolicies.bind(Map.of(), "DORA");

        assertThat(bound.rules()).isEmpty();
        assertThat(PolicyEvaluator.evaluate(bound, PolicyInput.builder().target("model", "gemini").build())
                .isDefaultAllow()).isTrue();
    }

    @Test
    void templateIsUnchangedByBinding() {
        ShippedPolicies.bind(Map.of("purpose-binding", "Art. 5(1)(b)"), "GDPR");

        assertThat(ShippedPolicies.template().rules().get(0).clause()).isEqualTo("${binding}");
        assertThat(ShippedPolicies.template().rules().get(0).then().reason())
                .isEqualTo("Purpose code is required under ${profile}");
    }

    @Test
    void bindingABlankClauseFailsFast() {
        Map<String, String> clauses = new LinkedHashMap<>();
        clauses.put("purpose-binding", " ");

        assertThatThrownBy(() -> ShippedPolicies.bind(clauses, "GDPR"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("builtin-purpose-binding")
                .hasMessageContaining("requires clause");
    }
}
