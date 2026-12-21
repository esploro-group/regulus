package group.esploro.regulus.adk.plugins.runner;

import com.google.adk.agents.LlmAgent;
import com.google.adk.agents.RunConfig;
import com.google.adk.events.Event;
import com.google.adk.runner.InMemoryRunner;
import com.google.adk.runner.Runner;
import com.google.adk.tools.FunctionTool;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import group.esploro.regulus.adk.plugins.AuditSink;
import group.esploro.regulus.adk.plugins.AuditTrail;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** One agent with three tools, a scripted model and the Regulus plugins, run through a real ADK Runner. */
final class AgentFixture {

    static final String APP = "regulus-test";
    static final String USER = "user-1";

    /** The tools the agent can call. Counters show whether a tool body actually ran. */
    public static final class Tools {
        final AtomicInteger transfers = new AtomicInteger();
        final AtomicInteger balances = new AtomicInteger();
        final List<String> lookups = Collections.synchronizedList(new ArrayList<>());
        volatile Runnable onBalance = () -> {};

        public Map<String, Object> transferFunds(Integer amount) {
            transfers.incrementAndGet();
            return Map.of("status", "sent", "amount", amount);
        }

        public Map<String, Object> getBalance(String account) {
            balances.incrementAndGet();
            onBalance.run();
            return Map.of("account", account, "balance", 1200);
        }

        /** A customer record with PII in a nested value, as a CRM lookup might return it. */
        public Map<String, Object> lookupCustomer(String customerId) {
            lookups.add(customerId);
            return Map.of("nino", "AB123456C", "notes", List.of("mail jo@example.com"));
        }
    }

    final ScriptedLlm model;
    final Tools tools = new Tools();
    final List<SealedAuditEvent> audit = Collections.synchronizedList(new ArrayList<>());
    final List<Map<String, Object>> auditMaps = Collections.synchronizedList(new ArrayList<>());
    final Runner runner;
    final RegulusPlugins regulus;

    AgentFixture(ScriptedLlm model, RegulusPlugins.Builder plugins) {
        this.model = model;
        AuditSink capture = new AuditSink() {
            @Override
            public void emit(Map<String, Object> event) {
                auditMaps.add(event);
            }

            @Override
            public void emitSealed(SealedAuditEvent sealed) {
                audit.add(sealed);
                emit(AuditTrail.toMap(sealed));
            }
        };
        this.regulus = plugins.auditSink(capture).build();
        LlmAgent agent = LlmAgent.builder()
                .name("assistant")
                .instruction("You help bank customers.")
                .model(model)
                .tools(FunctionTool.create(tools, "transferFunds"), FunctionTool.create(tools, "getBalance"),
                        FunctionTool.create(tools, "lookupCustomer"))
                .build();
        this.runner = new InMemoryRunner(agent, APP, regulus.asList());
    }

    /** Runs one turn in a new session with {@code state}, returning every event. */
    List<Event> run(String message, Map<String, Object> state) {
        String sessionId = UUID.randomUUID().toString();
        runner.sessionService()
                .createSession(APP, USER, new HashMap<String, Object>(state), sessionId)
                .blockingGet();
        Content content = Content.builder().role("user").parts(Part.fromText(message)).build();
        List<Event> events = new ArrayList<>();
        runner.runAsync(USER, sessionId, content, RunConfig.builder().build(), Map.of())
                .blockingForEach(events::add);
        return events;
    }

    static String text(List<Event> events) {
        StringBuilder sb = new StringBuilder();
        for (Event e : events) sb.append(e.stringifyContent()).append('\n');
        return sb.toString();
    }

    List<Map<String, Object>> auditWhere(String key, Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (auditMaps) {
            for (Map<String, Object> m : auditMaps) {
                Object details = m.get("details");
                Object v = m.containsKey(key) ? m.get(key)
                        : details instanceof Map<?, ?> d ? d.get(key) : null;
                if (value.equals(v)) out.add(m);
            }
        }
        return out;
    }

}
