package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.CallbackContext;
import com.google.adk.agents.InvocationContext;
import com.google.adk.agents.LlmAgent;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.PluginManager;
import com.google.genai.types.Content;
import com.google.genai.types.Part;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Translates between ADK callback types and the ADK-free Regulus control types.
 *
 * <p>Internal to the Regulus plugins; not a supported API.
 */
public final class AdkSupport {

    /** Key under which a Regulus refusal is reported in a tool result. */
    public static final String TOOL_RESULT_KEY = "regulus";

    private AdkSupport() {}

    public static CallContext context(CallbackContext cb) {
        InvocationContext ic = cb.invocationContext();
        return RegulusState.read(cb.state())
                .appName(ic.appName())
                .agentName(cb.agentName())
                .userId(cb.userId())
                .sessionId(cb.sessionId())
                .invocationId(cb.invocationId())
                .build();
    }

    public static CallContext context(InvocationContext ic) {
        return RegulusState.read(ic.session().state())
                .appName(ic.appName())
                .agentName(ic.agent() == null ? null : ic.agent().name())
                .userId(ic.userId())
                .sessionId(ic.session().id())
                .invocationId(ic.invocationId())
                .build();
    }

    /** The {@link RegulusAuditPlugin} registered on the same {@code Runner}, if any. */
    public static Optional<RegulusAuditPlugin> audit(InvocationContext ic) {
        if (ic.pluginManager() instanceof PluginManager pm) {
            return pm.getPlugin(RegulusAuditPlugin.NAME)
                    .filter(RegulusAuditPlugin.class::isInstance)
                    .map(RegulusAuditPlugin.class::cast);
        }
        return Optional.empty();
    }

    /** Records {@code decision} on the audit plugin of the invocation, if one is registered. */
    public static void record(InvocationContext ic, CallContext ctx, String phase, String target,
                       ControlDecision decision, Map<String, Object> extra) {
        audit(ic).ifPresent(a -> a.recordDecision(ctx, phase, target, decision, extra));
    }

    public static Content refusalContent(ControlDecision decision) {
        return Content.builder().role("model").parts(Part.fromText(decision.refusalMessage())).build();
    }

    public static LlmResponse refusalResponse(ControlDecision decision) {
        return LlmResponse.builder().content(refusalContent(decision)).turnComplete(true).build();
    }

    public static Map<String, Object> toolRefusal(ControlDecision decision) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("decision", decision.outcome().name().toLowerCase(Locale.ROOT));
        detail.put("control", decision.control());
        detail.put("code", decision.code());
        if (decision.reason() != null) detail.put("reason", decision.reason());
        if (decision.clause() != null) detail.put("clause", decision.clause());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("error", decision.refusalMessage());
        result.put(TOOL_RESULT_KEY, detail);
        return result;
    }

    /** Whether a tool result is a refusal produced by a Regulus control. */
    public static boolean isRefusal(Map<String, Object> result) {
        return result != null && result.get(TOOL_RESULT_KEY) instanceof Map<?, ?>;
    }

    /** The model a request goes to: the request's model, else the agent's configured model name. */
    public static String modelId(CallbackContext cb, LlmRequest.Builder request) {
        Optional<String> fromRequest = request.build().model();
        if (fromRequest.isPresent()) return fromRequest.get();
        return agentModel(cb.invocationContext());
    }

    public static String agentModel(InvocationContext ic) {
        if (ic.agent() instanceof LlmAgent agent) {
            return agent.model()
                    .flatMap(m -> m.modelName().or(() -> m.model().map(llm -> llm.model())))
                    .orElse(null);
        }
        return null;
    }

    /** Marks the invocation to end after the current step. */
    public static void endInvocation(InvocationContext ic) {
        ic.setEndInvocation(true);
    }

    public static LlmResponse withContent(LlmResponse response, Content content) {
        return response.toBuilder().content(content).build();
    }
}
