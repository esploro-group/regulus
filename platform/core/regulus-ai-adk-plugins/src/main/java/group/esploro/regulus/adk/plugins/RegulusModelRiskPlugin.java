package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.CallbackContext;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.BasePlugin;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import io.reactivex.rxjava3.core.Maybe;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Refuses model and code-executor invocations that exceed the tenant's
 * approved risk tier.
 *
 * <p>A model's tier comes from the {@link ModelRegistry}. A model the registry does not list is
 * refused (fail closed): an unregistered model cannot be distinguished from one registered as
 * {@link Tier#EXPERIMENTAL}, so it must not slip through a tenant's ceiling. The refusal is
 * written to the audit trail ({@code model_unregistered}) so the gap in the registry is visible.
 *
 * <p>Hooks used:
 * <ul>
 *   <li>{@code beforeModelCallback}: refuses a model whose tier is above the tenant's ceiling.</li>
 *   <li>{@code beforeToolCallback}: refuses a tool whose class is in
 *       {@link #HIGH_RISK_CODE_EXECUTORS} (tier {@code HIGH_RISK}) unless the tenant's ceiling
 *       is {@code HIGH_RISK}.</li>
 * </ul>
 *
 * <p>Maps to: EU AI Act Annex III (high-risk classification), PRA SS1/23 §3
 * (model risk tiering by materiality), FCA SYSC 4 (proportionality of controls
 * to materiality).
 */
public final class RegulusModelRiskPlugin extends BasePlugin {

    public static final String NAME = "regulus-model-risk";
    static final String CLAUSE = "PRA SS1/23 Principle 1 (model tiering)";

    public enum Tier {
        EXPERIMENTAL,
        STANDARD,
        REGULATED,
        HIGH_RISK
    }

    /** A model's tier and whether the registry lists it. */
    public record Assessment(String modelId, Tier tier, boolean registered) {}

    private final Tier tenantTier;
    private final ModelRegistry registry;

    private RegulusModelRiskPlugin(Tier tenantTier, ModelRegistry registry) {
        super(NAME);
        this.tenantTier = tenantTier;
        this.registry = registry;
    }

    public static RegulusModelRiskPlugin tier(Tier tenantTier) {
        return new RegulusModelRiskPlugin(tenantTier, ModelRegistry.defaultRegistry());
    }

    public static RegulusModelRiskPlugin tier(Tier tenantTier, ModelRegistry registry) {
        return new RegulusModelRiskPlugin(tenantTier, registry);
    }

    /** Code executors Regulus classifies as high-risk by default. */
    public static final Set<String> HIGH_RISK_CODE_EXECUTORS = Set.of(
            "com.google.adk.tools.ContainerCodeExecutor",
            "com.google.adk.tools.VertexAiCodeExecutor"
    );

    public Tier tenantTier() { return tenantTier; }
    public ModelRegistry registry() { return registry; }

    public Assessment assess(String modelId) {
        return new Assessment(modelId, registry.tierOf(modelId), registry.isRegistered(modelId));
    }

    /**
     * Decides a model call. Returns a block above the ceiling; a block tagged
     * {@code model_unregistered} for a model the registry does not list (fail closed, since an
     * unknown model cannot be told apart from one registered as {@code EXPERIMENTAL}); else a
     * plain allow.
     */
    public ControlDecision evaluateModel(CallContext ctx, String modelId) {
        Assessment a = assess(modelId);
        if (a.tier().compareTo(tenantTier) > 0) {
            return ControlDecision.block(NAME, "model_tier_exceeded",
                    "Model " + modelId + " is tier " + a.tier() + ", above the tenant ceiling " + tenantTier + ".",
                    CLAUSE);
        }
        if (!a.registered()) {
            return ControlDecision.block(NAME, "model_unregistered",
                    "Model " + modelId + " is not in the model registry and is not allowed under any ceiling; "
                            + "failing closed (assigned tier " + a.tier() + ").",
                    CLAUSE);
        }
        return ControlDecision.ALLOW;
    }

    /** Decides a tool call by the tool's implementation class. */
    public ControlDecision evaluateTool(CallContext ctx, String toolName, String toolClass) {
        if (toolClass != null && HIGH_RISK_CODE_EXECUTORS.contains(toolClass)
                && Tier.HIGH_RISK.compareTo(tenantTier) > 0) {
            return ControlDecision.block(NAME, "code_executor_tier_exceeded",
                    "Tool " + toolName + " executes code (tier HIGH_RISK), above the tenant ceiling "
                            + tenantTier + ".", CLAUSE);
        }
        return ControlDecision.ALLOW;
    }

    /** Audit details for a model decision. */
    public Map<String, Object> details(String modelId) {
        Assessment a = assess(modelId);
        Map<String, Object> m = new LinkedHashMap<>();
        if (modelId != null) m.put("model", modelId);
        m.put("model_tier", a.tier().name());
        m.put("model_registered", a.registered());
        m.put("tenant_tier", tenantTier.name());
        return m;
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<LlmResponse> beforeModelCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(callbackContext);
            String model = AdkSupport.modelId(callbackContext, llmRequest);
            ControlDecision d = evaluateModel(ctx, model);
            if (d.control() != null) {
                AdkSupport.record(callbackContext.invocationContext(), ctx, "model", model, d, details(model));
            }
            return d.isAllowed() ? Maybe.empty() : Maybe.just(AdkSupport.refusalResponse(d));
        });
    }

    @Override
    public Maybe<Map<String, Object>> beforeToolCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                         ToolContext toolContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(toolContext);
            ControlDecision d = evaluateTool(ctx, tool.name(), tool.getClass().getName());
            if (d.isAllowed()) return Maybe.empty();
            AdkSupport.record(toolContext.invocationContext(), ctx, "tool", tool.name(), d,
                    Map.of("tool_tier", Tier.HIGH_RISK.name(), "tenant_tier", tenantTier.name()));
            return Maybe.just(AdkSupport.toolRefusal(d));
        });
    }
}
