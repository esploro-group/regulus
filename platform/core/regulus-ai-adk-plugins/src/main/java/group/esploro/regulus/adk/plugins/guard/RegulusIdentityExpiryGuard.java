package group.esploro.regulus.adk.plugins.guard;

import com.google.adk.agents.CallbackContext;
import com.google.adk.agents.InvocationContext;
import com.google.adk.models.LlmRequest;
import com.google.adk.models.LlmResponse;
import com.google.adk.plugins.BasePlugin;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import com.google.genai.types.Content;
import group.esploro.regulus.adk.plugins.AdkSupport;
import group.esploro.regulus.adk.plugins.CallContext;
import group.esploro.regulus.adk.plugins.ControlDecision;
import group.esploro.regulus.adk.plugins.PolicyDecision;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Refuses model and tool calls once the caller's token has expired. This is the runtime
 * enforcement point for {@link Identity.Provenance#tokenExpiry()} — {@code IdentityHolder.get()}
 * deliberately does <em>not</em> throw, because non-policy callers (such as audit-log enrichment
 * reading historical Identity) would be broken by unconditional expiry rejection.
 *
 * <p>Where the expiry comes from, in order: the {@link group.esploro.regulus.adk.plugins.RegulusState#IDENTITY_EXPIRES_AT}
 * session-state value; else the {@link Identity} bound to {@link IdentityHolder} on the thread
 * that started the run (captured in {@code beforeRunCallback}, because ADK may run later
 * callbacks on other threads).
 *
 * <p>Hooks used: {@code beforeRunCallback} (capture), {@code beforeModelCallback} and
 * {@code beforeToolCallback} (check), {@code afterRunCallback} (release). Register it before the
 * policy plugin so expired callers never reach purpose-binding or consent checks; see
 * {@code RegulusPlugins}.
 *
 * <p>Absent-Identity is intentionally <strong>permitted</strong> here —
 * deployments without an inbound IdentityAdapter must still function for
 * internal callers; expiry can only matter when a token is present.
 */
public final class RegulusIdentityExpiryGuard extends BasePlugin {

    public static final String NAME = "regulus-identity-expiry";
    static final String CODE = "regulus.identity.token_expired";
    static final String CLAUSE = "regulus.security.identity_expiry";

    private final Clock clock;
    private final Map<String, Identity> boundAtRunStart = new ConcurrentHashMap<>();

    public RegulusIdentityExpiryGuard() {
        this(Clock.systemUTC());
    }

    public RegulusIdentityExpiryGuard(Clock clock) {
        super(NAME);
        this.clock = clock;
    }

    /**
     * Evaluates the current thread's bound {@link Identity}. Returns
     * {@code Optional.empty()} when the call should proceed; returns a
     * populated {@link PolicyDecision.Block} when the bound Identity is
     * expired.
     */
    public Optional<PolicyDecision.Block> evaluate() {
        return IdentityHolder.get().flatMap(this::evaluate);
    }

    /** Evaluates a given {@link Identity}. */
    public Optional<PolicyDecision.Block> evaluate(Identity id) {
        if (id.isExpired(clock.instant())) {
            return Optional.of(new PolicyDecision.Block(
                    CODE,
                    "Caller Identity token expired at " + id.provenance().tokenExpiry()
                            + " (adapter=" + id.provenance().adapterId() + ")",
                    // No specific regulatory clause — this is a Regulus internal precondition
                    CLAUSE));
        }
        return Optional.empty();
    }

    /** Decides a call from its context: the expiry it carries, if any. */
    public ControlDecision evaluate(CallContext ctx) {
        Instant expiry = ctx.identityExpiresAt();
        if (expiry != null && !clock.instant().isBefore(expiry)) {
            return ControlDecision.block(NAME, CODE, "Caller token expired at " + expiry + ".", CLAUSE);
        }
        return ControlDecision.ALLOW;
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<Content> beforeRunCallback(InvocationContext invocationContext) {
        return Maybe.defer(() -> {
            IdentityHolder.get().ifPresent(id -> boundAtRunStart.put(invocationContext.invocationId(), id));
            return Maybe.empty();
        });
    }

    @Override
    public Completable afterRunCallback(InvocationContext invocationContext) {
        return Completable.fromRunnable(() -> boundAtRunStart.remove(invocationContext.invocationId()));
    }

    @Override
    public Maybe<LlmResponse> beforeModelCallback(CallbackContext callbackContext, LlmRequest.Builder llmRequest) {
        return Maybe.defer(() -> check(callbackContext, "model").map(AdkSupport::refusalResponse));
    }

    @Override
    public Maybe<Map<String, Object>> beforeToolCallback(BaseTool tool, Map<String, Object> toolArgs,
                                                         ToolContext toolContext) {
        return Maybe.defer(() -> check(toolContext, "tool").map(AdkSupport::toolRefusal));
    }

    private Maybe<ControlDecision> check(CallbackContext cb, String phase) {
        CallContext ctx = AdkSupport.context(cb);
        ControlDecision d;
        if (ctx.identityExpiresAt() != null) {
            d = evaluate(ctx);
        } else {
            Identity bound = boundAtRunStart.get(cb.invocationId());
            d = bound == null ? ControlDecision.ALLOW : evaluate(bound)
                    .map(b -> ControlDecision.block(NAME, b.code(), b.reason(), b.clauseCitation()))
                    .orElse(ControlDecision.ALLOW);
        }
        if (d.isAllowed()) return Maybe.empty();
        AdkSupport.record(cb.invocationContext(), ctx, phase, null, d, Map.of());
        return Maybe.just(d);
    }
}
