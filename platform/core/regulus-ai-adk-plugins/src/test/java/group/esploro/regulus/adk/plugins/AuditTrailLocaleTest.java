package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The decision name is a documented value ({@code require_confirmation}, ...) that is sealed into
 * the audit chain, so it must not depend on the JVM's default locale. Under Turkish, a locale-less
 * {@code toLowerCase()} turns {@code I} into the dotless {@code ı}.
 */
class AuditTrailLocaleTest {

    private Locale original;

    @BeforeEach
    void useTurkishLocale() {
        original = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(original);
    }

    private static ControlDecision confirmation() {
        return ControlDecision.requireConfirmation(
                "regulus-test", "needs_approval", "A human must approve this call", "Clause 1");
    }

    @Test
    void theTurkishLocaleReallyBreaksLocaleLessLowerCasing() {
        // Guards the two tests below against passing vacuously if the locale is not applied.
        assertThat("REQUIRE_CONFIRMATION".toLowerCase(Locale.getDefault()))
                .isNotEqualTo("require_confirmation");
    }

    @Test
    void auditRecordNamesTheDecisionInRootCase() {
        AuditTrail trail = new AuditTrail(event -> { });

        var sealed = trail.recordDecision("profile", null, "tool", "transfer_funds", confirmation(), Map.of());

        assertThat(sealed.event().details()).containsEntry("decision", "require_confirmation");
    }

    @Test
    void toolRefusalNamesTheDecisionInRootCase() {
        Map<String, Object> refusal = AdkSupport.toolRefusal(confirmation());

        Map<?, ?> detail = (Map<?, ?>) refusal.get(AdkSupport.TOOL_RESULT_KEY);
        assertThat(detail.get("decision")).isEqualTo("require_confirmation");
    }
}
