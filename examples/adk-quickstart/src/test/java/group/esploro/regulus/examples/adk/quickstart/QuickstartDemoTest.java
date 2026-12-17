package group.esploro.regulus.examples.adk.quickstart;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the quickstart exactly as {@code bootRun} does and checks each control took effect. */
@SpringBootTest(properties = "regulus.adk.audit.file=build/test-regulus-audit.jsonl")
@ExtendWith(OutputCaptureExtension.class)
class QuickstartDemoTest {

    @Test
    void everyControlTakesEffect(CapturedOutput output) {
        String out = output.getOut();
        assertThat(out).contains("regulus-audit -> regulus-kill-switch -> regulus-identity-expiry"
                + " -> regulus-data-residency -> regulus-policy -> regulus-model-risk -> regulus-privacy");
        assertThat(out).contains("model saw: My NINO is <NINO_1> and my email is <EMAIL_1>. What is my balance?");
        assertThat(out).contains("agent: Your balance is 1200 GBP.");
        assertThat(out).contains("missing_purpose");
        assertThat(out).contains("residency_violation");
        assertThat(out).contains("kill_switch_active");
        assertThat(out).contains("agent: You said: Hello");
        assertThat(out).containsPattern("Audit chain: \\d+ events in .*, hash chain verified");
    }
}
