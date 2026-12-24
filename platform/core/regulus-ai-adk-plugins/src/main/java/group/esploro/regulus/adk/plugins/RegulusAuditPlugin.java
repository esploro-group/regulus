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
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;

import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Writes a hash-chained audit record of what the agent did and of every decision the other
 * Regulus controls made.
 *
 * <p>Hooks used (all observe only: they never return a value, so they never short-circuit
 * another plugin):
 * <ul>
 *   <li>{@code beforeAgentCallback}: {@code agent.start}.</li>
 *   <li>{@code afterModelCallback}: {@code model.call}, with model, finish reason and token
 *       counts. Prompt and response text are not recorded.</li>
 *   <li>{@code afterToolCallback}: {@code tool.call}, with the tool name and argument names.
 *       A tool call refused by a Regulus control is not recorded here, because the control
 *       already recorded its decision.</li>
 *   <li>{@code onModelErrorCallback}, {@code onToolErrorCallback}, {@code onRunErrorCallback}:
 *       {@code error}.</li>
 * </ul>
 *
 * <p>The other Regulus plugins find this plugin on the {@code Runner} by its name
 * ({@link #NAME}) and record their blocks, confirmations and redactions through
 * {@link #recordDecision}. A call blocked by an earlier plugin is therefore still audited,
 * which a later plugin's callback could not guarantee: ADK skips the remaining plugins once one
 * returns a value. Put this plugin first; see {@link RegulusPlugins}.
 *
 * <p>Maps to: EU AI Act Arts. 12 (logging) and 19 (log retention);
 * GDPR Art. 30 (records of processing); FCA SYSC 9 (record-keeping);
 * DORA Art. 12 (ICT incident records); UK NHS DSPT 6.x (incident management).
 */
public final class RegulusAuditPlugin extends BasePlugin {

    public static final String NAME = "regulus-audit";

    private final ComplianceProfile profile;
    private final AuditTrail trail;

    private RegulusAuditPlugin(ComplianceProfile profile, AuditTrail trail) {
        super(NAME);
        this.profile = profile;
        this.trail = trail;
    }

    public static Builder forProfile(ComplianceProfile profile) {
        return new Builder(profile);
    }

    public ComplianceProfile profile() { return profile; }
    public AuditSink sink() { return trail.sink(); }
    public AuditTrail trail() { return trail; }

    /** Records a decision made by a Regulus control. Used by the other plugins and the control plane. */
    public SealedAuditEvent recordDecision(CallContext ctx, String phase, String target,
                                           ControlDecision decision, Map<String, Object> extra) {
        return trail.recordDecision(profile == null ? null : profile.id(), ctx, phase, target, decision, extra);
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<Content> beforeAgentCallback(BaseAgent agent, CallbackContext callbackContext) {
        return Maybe.defer(() -> {
            trail.recordAction(AdkSupport.context(callbackContext), AuditEvent.EventType.AGENT_INVOCATION,
                    "agent.start", agent.name(), AuditEvent.Outcome.SUCCESS, null, Map.of());
            return Maybe.empty();
        });
    }

    @Override
    public Maybe<LlmResponse> afterModelCallback(CallbackContext callbackContext, LlmResponse llmResponse) {
        return Maybe.defer(() -> {
            Map<String, Object> details = new TreeMap<>();
            String model = llmResponse.modelVersion()
                    .orElseGet(() -> AdkSupport.agentModel(callbackContext.invocationContext()));
            if (model != null) details.put("model", model);
            llmResponse.finishReason().ifPresent(r -> details.put("finish_reason", r.toString()));
            llmResponse.errorCode().ifPresent(r -> details.put("error_code", r.toString()));
            llmResponse.partial().ifPresent(p -> details.put("partial", p));
            llmResponse.usageMetadata().ifPresent(u -> {
                u.promptTokenCount().ifPresent(n -> details.put("input_tokens", n));
                u.candidatesTokenCount().ifPresent(n -> details.put("output_tokens", n));
            });
            AuditEvent.Outcome outcome = llmResponse.errorCode().isPresent()
                    ? AuditEvent.Outcome.FAILURE : AuditEvent.Outcome.SUCCESS;
            trail.recordAction(AdkSupport.context(callbackContext), AuditEvent.EventType.LLM_CALL,
                    "model.call", model, outcome, llmResponse.errorMessage().orElse(null), details);
            return Maybe.empty();
        });
    }

    @Override
    public Maybe<Map<String, Object>> afterToolCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                        ToolContext toolContext, Map<String, Object> result) {
        return Maybe.defer(() -> {
            if (AdkSupport.isRefusal(result)) {
                return Maybe.empty(); // the refusing control recorded the decision
            }
            Map<String, Object> details = new TreeMap<>();
            details.put("argument_names", toolArgs == null ? java.util.List.of()
                    : java.util.List.copyOf(new TreeSet<>(toolArgs.keySet())));
            trail.recordAction(AdkSupport.context(toolContext), AuditEvent.EventType.TOOL_EXECUTION,
                    "tool.call", tool.name(), AuditEvent.Outcome.SUCCESS, null, details);
            return Maybe.empty();
        });
    }

    @Override
    public Maybe<LlmResponse> onModelErrorCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest,
                                                   Throwable error) {
        return Maybe.defer(() -> {
            trail.recordAction(AdkSupport.context(callbackContext), AuditEvent.EventType.ERROR, "model.error",
                    AdkSupport.modelId(callbackContext, llmRequest), AuditEvent.Outcome.FAILURE,
                    error.getClass().getName(), Map.of());
            return Maybe.empty();
        });
    }

    @Override
    public Maybe<Map<String, Object>> onToolErrorCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                          ToolContext toolContext, Throwable error) {
        return Maybe.defer(() -> {
            trail.recordAction(AdkSupport.context(toolContext), AuditEvent.EventType.ERROR, "tool.error",
                    tool.name(), AuditEvent.Outcome.FAILURE, error.getClass().getName(), Map.of());
            return Maybe.empty();
        });
    }

    @Override
    public Completable onRunErrorCallback(InvocationContext invocationContext, Throwable error) {
        return Completable.fromRunnable(() -> trail.recordAction(AdkSupport.context(invocationContext),
                AuditEvent.EventType.ERROR, "run.error", invocationContext.appName(),
                AuditEvent.Outcome.FAILURE, error.getClass().getName(), Map.of()));
    }

    public static final class Builder {
        private final ComplianceProfile profile;
        private AuditSink sink;
        private AuditTrail trail;
        private String policyDigest;

        Builder(ComplianceProfile profile) { this.profile = profile; }

        public Builder toKafka(String topic) {
            this.sink = AuditSink.kafka(topic);
            return this;
        }

        public Builder toSink(AuditSink sink) {
            this.sink = sink;
            return this;
        }

        /** Appends sealed events to a JSON-lines file that {@code regulus audit verify} checks. */
        public Builder toJsonl(Path file) {
            this.sink = AuditSink.jsonl(file);
            return this;
        }

        /** Shares an existing trail (one hash chain), for example with the control-plane server. */
        public Builder trail(AuditTrail trail) {
            this.trail = trail;
            return this;
        }

        /**
         * Records {@code digest} as {@code details.policy_digest} on every decision. A shared
         * {@link #trail(AuditTrail)} carries its own digest instead, so set it there.
         */
        public Builder policyDigest(String digest) {
            this.policyDigest = digest;
            return this;
        }

        public RegulusAuditPlugin build() {
            if (trail != null && policyDigest != null) {
                throw new IllegalStateException(
                        "a shared trail records its own policy digest: pass it to new AuditTrail(sink, policyDigest)");
            }
            if (trail == null) {
                trail = new AuditTrail(sink == null ? AuditSink.stdout() : sink, policyDigest);
            }
            return new RegulusAuditPlugin(profile, trail);
        }
    }
}
