package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.CallbackContext;
import com.google.adk.events.ToolConfirmation;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.BasePlugin;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import group.esploro.regulus.compliance.ComplianceProfile;
import io.reactivex.rxjava3.core.Maybe;

import java.util.Map;
import java.util.Optional;

/**
 * Enforces Regulus policy guards on every model and tool call.
 *
 * <p>Hooks used:
 * <ul>
 *   <li>{@code beforeModelCallback}: asks the {@link PolicyDecider} about the call (purpose
 *       binding, Art. 22 safeguards, vulnerable-customer handling, and any guard a custom decider
 *       adds). A block, or a required confirmation, replaces the model call with a refusal.</li>
 *   <li>{@code beforeToolCallback}: the same for tool calls. A block replaces the tool result with
 *       a refusal. A required confirmation asks for one through ADK's {@code ToolConfirmation};
 *       once a human confirms, the tool runs.</li>
 * </ul>
 *
 * <p>Every block and confirmation request is written to the audit trail by this plugin.
 *
 * <p>Maps to:
 * <ul>
 *   <li>EU AI Act Arts. 14 (human oversight), 26 (deployer obligations);</li>
 *   <li>GDPR / UK GDPR Arts. 5(1)(b) (purpose limitation), 22 (automated decisions);</li>
 *   <li>FCA Consumer Duty FG22/5 (four outcomes).</li>
 * </ul>
 */
public final class RegulusPolicyPlugin extends BasePlugin {

    public static final String NAME = "regulus-policy";

    private final ComplianceProfile profile;
    private final PolicyDecider decider;

    private RegulusPolicyPlugin(ComplianceProfile profile, PolicyDecider decider) {
        super(NAME);
        this.profile = profile;
        this.decider = decider;
    }

    /** Factory: build a policy plugin from a composite profile. */
    public static RegulusPolicyPlugin fromProfile(ComplianceProfile profile) {
        return new RegulusPolicyPlugin(profile, PolicyDecider.fromProfile(profile));
    }

    /** Factory: build with a custom decider (useful in tests and bespoke deployments). */
    public static RegulusPolicyPlugin withDecider(ComplianceProfile profile, PolicyDecider decider) {
        return new RegulusPolicyPlugin(profile, decider);
    }

    public ComplianceProfile profile() { return profile; }
    public PolicyDecider decider() { return decider; }

    /**
     * Decides a call.
     *
     * @param targetKind {@code "model"} or {@code "tool"}
     * @param targetId   model id or tool name
     */
    public ControlDecision evaluate(CallContext ctx, String targetKind, String targetId) {
        return evaluate(ctx, targetKind, targetId, Map.of());
    }

    /**
     * Decides a call, with the tool arguments of a {@code tool} call exposed to the policy as
     * {@code when.args.<name>}.
     *
     * @param targetKind {@code "model"} or {@code "tool"}
     * @param targetId   model id or tool name
     * @param args       tool arguments, or {@code null} when the call has none
     */
    public ControlDecision evaluate(CallContext ctx, String targetKind, String targetId,
                                    Map<String, Object> args) {
        return ControlDecision.fromPolicy(NAME, decider.decide(ctx.toPolicyContext(targetKind, targetId, args)));
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<LlmResponse> beforeModelCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(callbackContext);
            String model = AdkSupport.modelId(callbackContext, llmRequest);
            ControlDecision d = evaluate(ctx, "model", model);
            if (d.isAllowed()) return Maybe.empty();
            // ADK has no confirmation step for model calls, so a required confirmation refuses the
            // call with its reason; the application routes the case to a human.
            AdkSupport.record(callbackContext.invocationContext(), ctx, "model", model, d, Map.of());
            return Maybe.just(AdkSupport.refusalResponse(d));
        });
    }

    @Override
    public Maybe<Map<String, Object>> beforeToolCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                         ToolContext toolContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(toolContext);
            ControlDecision d = evaluate(ctx, "tool", tool.name(), toolArgs);
            if (d.isAllowed()) return Maybe.empty();

            if (d.outcome() == ControlDecision.Outcome.REQUIRE_CONFIRMATION) {
                Optional<ToolConfirmation> confirmation = toolContext.toolConfirmation();
                if (confirmation.isPresent()) {
                    boolean confirmed = confirmation.get().confirmed();
                    ControlDecision answered = confirmed
                            ? ControlDecision.allow(NAME, d.code(), "Confirmed by a human: " + d.reason(), d.clause())
                            : ControlDecision.block(NAME, d.code(), "Declined by a human: " + d.reason(), d.clause());
                    AdkSupport.record(toolContext.invocationContext(), ctx, "tool", tool.name(), answered,
                            Map.of("confirmation", confirmed ? "confirmed" : "declined"));
                    return confirmed ? Maybe.empty() : Maybe.just(AdkSupport.toolRefusal(answered));
                }
                toolContext.requestConfirmation(d.refusalMessage());
            }
            AdkSupport.record(toolContext.invocationContext(), ctx, "tool", tool.name(), d, Map.of());
            return Maybe.just(AdkSupport.toolRefusal(d));
        });
    }
}
