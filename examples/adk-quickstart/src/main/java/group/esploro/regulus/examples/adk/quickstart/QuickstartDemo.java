package group.esploro.regulus.examples.adk.quickstart;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.adk.agents.RunConfig;
import com.google.adk.events.Event;
import com.google.adk.runner.Runner;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.adk.plugins.RegulusState;
import group.esploro.regulus.adk.spring.RegulusAdkProperties;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Runs one turn per control through the Regulus-wrapped ADK {@code Runner} and prints what happened. */
@Component
@ConditionalOnProperty(name = "quickstart.demo", havingValue = "true", matchIfMissing = true)
class QuickstartDemo implements CommandLineRunner {

    private static final String USER = "customer-42";

    private final Runner runner;
    private final RegulusPlugins regulus;
    private final StubModel model;
    private final RegulusAdkProperties props;
    private final PrintStream out = System.out;

    QuickstartDemo(Runner runner, RegulusPlugins regulus, StubModel model, RegulusAdkProperties props) {
        this.runner = runner;
        this.regulus = regulus;
        this.model = model;
        this.props = props;
    }

    @Override
    public void run(String... args) throws Exception {
        out.println();
        out.println("Regulus plugins on the ADK Runner, in order: " + names());
        out.println();

        Map<String, Object> ok = Map.of(
                RegulusState.PURPOSE_CODE, "account-servicing",
                RegulusState.REGION, "europe-west2");

        turn("1. PII is redacted before the model sees it",
                "My NINO is AB123456C and my email is jane@example.com. What is my balance?", ok, true);

        Map<String, Object> noPurpose = new HashMap<>(ok);
        noPurpose.remove(RegulusState.PURPOSE_CODE);
        turn("2. A call with no purpose code is blocked (UK GDPR Art. 5(1)(b))", "What is my balance?", noPurpose, false);

        Map<String, Object> wrongRegion = new HashMap<>(ok);
        wrongRegion.put(RegulusState.REGION, "us-central1");
        turn("3. A call routed outside europe-west2 is refused", "What is my balance?", wrongRegion, false);

        regulus.killSwitch().store().activate("agent:assistant", "ops-alice", "suspected mis-selling");
        turn("4. The kill switch stops the agent", "What is my balance?", ok, false);
        regulus.killSwitch().store().requestDeactivate("agent:assistant", "ops-alice", "resolved");
        regulus.killSwitch().store().confirmDeactivate("agent:assistant", "ops-bob");
        turn("5. Two operators switch it back off, and the agent runs again", "Hello", ok, false);

        verifyAudit();
    }

    private void turn(String title, String message, Map<String, Object> state, boolean showModelInput) {
        String sessionId = UUID.randomUUID().toString();
        runner.sessionService().createSession(runner.appName(), USER, new HashMap<>(state), sessionId).blockingGet();
        List<Event> events = new ArrayList<>();
        runner.runAsync(USER, sessionId, Content.builder().role("user").parts(Part.fromText(message)).build(),
                        RunConfig.builder().build(), Map.of())
                .blockingForEach(events::add);
        out.println(title);
        out.println("   user:  " + message);
        String reply = events.isEmpty() ? "" : events.get(events.size() - 1).stringifyContent();
        if (showModelInput) out.println("   model saw: " + model.lastUserText());
        out.println("   agent: " + reply);
        out.println();
    }

    private void verifyAudit() throws Exception {
        Path file = Path.of(props.getAdk().getAudit().getFile());
        if (!Files.exists(file)) {
            out.println("Audit sink is " + props.getAdk().getAudit().getSink() + "; no chain file to verify.");
            return;
        }
        ObjectMapper mapper = JsonMapper.builder().addModule(new JavaTimeModule()).addModule(new Jdk8Module()).build();
        List<SealedAuditEvent> chain = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (!line.isBlank()) chain.add(mapper.readValue(line, SealedAuditEvent.class));
        }
        boolean ok = new HashChainAuditChain().verify(chain);
        out.println("Audit chain: " + chain.size() + " events in " + file + ", hash chain "
                + (ok ? "verified" : "BROKEN"));
        out.println("Check it yourself: java -jar regulus-cli.jar audit verify " + file.toAbsolutePath());
    }

    private String names() {
        return String.join(" -> ", runner.pluginManager().getPlugins().stream().map(p -> p.getName()).toList());
    }
}
