package group.esploro.regulus.examples.adk.quickstart;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.tools.FunctionTool;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * ADK + Regulus quickstart: one ADK agent, and the Regulus plugins registered on its
 * {@code Runner} by the Regulus ADK Spring Boot starter.
 *
 * <p>The application only defines the agent. The starter reads {@code application.yaml}
 * (EU AI Act + UK GDPR + FCA SYSC, a {@code europe-west2} residency pin, a dual-control kill
 * switch, a {@code STANDARD} model-risk ceiling, a JSON-lines audit chain) and builds the
 * {@code Runner}. {@link QuickstartDemo} then runs a few turns that exercise each control.
 *
 * <p>The model is {@link StubModel}, so this runs offline with no API key.
 */
@SpringBootApplication
public class RegulusAdkQuickstartApplication {

    public static void main(String[] args) {
        // A console demo: exit once QuickstartDemo has run, even though Regulus starters keep a
        // scheduler thread alive for long-running services.
        System.exit(SpringApplication.exit(SpringApplication.run(RegulusAdkQuickstartApplication.class, args)));
    }

    @Bean
    StubModel stubModel() {
        return new StubModel();
    }

    @Bean
    BaseAgent rootAgent(StubModel model) {
        return LlmAgent.builder()
                .name("assistant")
                .description("Answers questions about a customer's bank account.")
                .instruction("You help bank customers with their accounts.")
                .model(model)
                .tools(FunctionTool.create(new BankTools(), "getBalance"))
                .build();
    }
}
