package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.CallbackContext;
import com.google.adk.agents.InvocationContext;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.BasePlugin;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import com.google.genai.types.Content;
import io.reactivex.rxjava3.core.Maybe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Dual-control (4-eyes) kill switch enforced on every agent invocation.
 *
 * <p>Scopes checked, in order: {@code global}, {@code app:<app name>},
 * {@code tenant:<tenant id>} and {@code agent:<agent name>}. If any is active the control
 * decides {@link ControlDecision.Outcome#HALT}.
 *
 * <p>Hooks used:
 * <ul>
 *   <li>{@code beforeRunCallback}: a halted run returns a refusal and the agent never starts.</li>
 *   <li>{@code beforeAgentCallback}, {@code beforeModelCallback}, {@code beforeToolCallback}: a
 *       switch flipped during a run stops it at the next agent, model or tool step; the
 *       invocation is marked to end.</li>
 * </ul>
 *
 * <p>Activation is unilateral; deactivation needs a second operator
 * ({@link KillSwitchStore#requestDeactivate} then {@link KillSwitchStore#confirmDeactivate}).
 *
 * <p>This plugin is the switch the agent reads. To change it with a record on the sealed audit
 * chain, use {@link RegulusControlPlane#activateKillSwitch},
 * {@link RegulusControlPlane#requestKillSwitchDeactivation} and
 * {@link RegulusControlPlane#confirmKillSwitchDeactivation} (from {@link RegulusPlugins#controlPlane()}),
 * which {@code regulus-server} also uses. Calling the store directly changes the switch without an
 * audit event.
 *
 * <p>Maps to: PRA PS21/3 (algorithmic-trading kill switches), PRA SS1/23 §6
 * (rapid model switch-off), EU AI Act Art. 14 (human oversight / interruption),
 * UK Consumer Duty (the ability to halt customer-harm scenarios immediately).
 */
public final class RegulusKillSwitchPlugin extends BasePlugin {

    public static final String NAME = "regulus-kill-switch";
    public static final String GLOBAL_SCOPE = "global";
    static final String CLAUSE = "EU AI Act Art. 14(4)(e)";

    private final KillSwitchStore store;
    private final boolean dualControl;

    private RegulusKillSwitchPlugin(KillSwitchStore store, boolean dualControl) {
        super(NAME);
        this.store = store;
        this.dualControl = dualControl;
    }

    /** Default: dual-control, in-memory store (suitable for examples and tests). */
    public static RegulusKillSwitchPlugin dualControl() {
        return new RegulusKillSwitchPlugin(new InMemoryKillSwitchStore(), true);
    }

    /** Wire to a custom store (Postgres / Firestore / etc.). */
    public static RegulusKillSwitchPlugin withStore(KillSwitchStore store) {
        return new RegulusKillSwitchPlugin(store, true);
    }

    public KillSwitchStore store() { return store; }
    public boolean isDualControl() { return dualControl; }

    /** The scopes checked for {@code ctx}, most general first. */
    public static List<String> scopesFor(CallContext ctx) {
        List<String> scopes = new ArrayList<>();
        scopes.add(GLOBAL_SCOPE);
        if (ctx.appName() != null) scopes.add("app:" + ctx.appName());
        if (ctx.tenantId() != null) scopes.add("tenant:" + ctx.tenantId());
        if (ctx.agentName() != null) scopes.add("agent:" + ctx.agentName());
        return scopes;
    }

    /** {@code HALT} if a switch covering {@code ctx} is active, else allow. */
    public ControlDecision evaluate(CallContext ctx) {
        for (String scope : scopesFor(ctx)) {
            if (store.isActive(scope)) {
                return ControlDecision.halt(NAME, "kill_switch_active",
                        "The kill switch for scope '" + scope + "' is active.", CLAUSE);
            }
        }
        return ControlDecision.ALLOW;
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<Content> beforeRunCallback(InvocationContext invocationContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(invocationContext);
            ControlDecision d = evaluate(ctx);
            if (d.isAllowed()) return Maybe.empty();
            AdkSupport.record(invocationContext, ctx, "run", ctx.appName(), d, Map.of());
            return Maybe.just(AdkSupport.refusalContent(d));
        });
    }

    @Override
    public Maybe<Content> beforeAgentCallback(BaseAgent agent, CallbackContext callbackContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(callbackContext);
            ControlDecision d = evaluate(ctx);
            if (d.isAllowed()) return Maybe.empty();
            halt(callbackContext, ctx, "agent", agent.name(), d);
            return Maybe.just(AdkSupport.refusalContent(d));
        });
    }

    @Override
    public Maybe<LlmResponse> beforeModelCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(callbackContext);
            ControlDecision d = evaluate(ctx);
            if (d.isAllowed()) return Maybe.empty();
            halt(callbackContext, ctx, "model", AdkSupport.modelId(callbackContext, llmRequest), d);
            return Maybe.just(AdkSupport.refusalResponse(d));
        });
    }

    @Override
    public Maybe<Map<String, Object>> beforeToolCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                         ToolContext toolContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(toolContext);
            ControlDecision d = evaluate(ctx);
            if (d.isAllowed()) return Maybe.empty();
            halt(toolContext, ctx, "tool", tool.name(), d);
            return Maybe.just(AdkSupport.toolRefusal(d));
        });
    }

    private static void halt(CallbackContext cb, CallContext ctx, String phase, String target, ControlDecision d) {
        AdkSupport.record(cb.invocationContext(), ctx, phase, target, d, Map.of());
        AdkSupport.endInvocation(cb.invocationContext());
    }
}
