package group.esploro.regulus.adk.plugins;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.CallbackContext;
import com.google.adk.plugins.BasePlugin;
import com.google.genai.types.Content;
import group.esploro.regulus.compliance.ResidencyPolicy;
import io.reactivex.rxjava3.core.Maybe;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Refuses to run an agent outside the regions the tenant allows. Fail-closed: when an allowlist is
 * set and no region is known for a call, the call is blocked.
 *
 * <p>The region of a call is the {@link RegulusState#REGION} session-state value if set, else the
 * deployment region given with {@link #withDeploymentRegion}. The ADK session, memory and artifact
 * service wrappers in {@code regulus-ai-adk-services} check their own regions when they are built.
 *
 * <p>Hooks used:
 * <ul>
 *   <li>Construction: {@link #withDeploymentRegion} throws if the deployment region is outside the
 *       allowlist, so a misconfigured application does not start.</li>
 *   <li>{@code beforeAgentCallback}: per-call check, which catches a call routed to another
 *       region at run time. A blocked agent returns a refusal instead of running.</li>
 * </ul>
 *
 * <p>Maps to: GDPR / UK GDPR Arts. 44-49 (cross-border transfers), FCA SYSC 13
 * (operational risk including data localisation), PRA SS2/21 §6, NHS DSPT
 * (UK-only for confidential patient information).
 */
public final class RegulusDataResidencyPlugin extends BasePlugin {

    public static final String NAME = "regulus-data-residency";
    static final String CLAUSE = "GDPR Arts. 44-49";

    private final ResidencyPolicy policy;
    private final String deploymentRegion;

    private RegulusDataResidencyPlugin(ResidencyPolicy policy, String deploymentRegion) {
        super(NAME);
        this.policy = policy;
        this.deploymentRegion = deploymentRegion;
        if (deploymentRegion != null && !permits(deploymentRegion)) {
            throw new IllegalStateException("Deployment region " + deploymentRegion
                    + " is outside the residency allowlist " + new TreeSet<>(policy.allowedRegions()));
        }
    }

    public static RegulusDataResidencyPlugin allow(String... regions) {
        return new RegulusDataResidencyPlugin(new ResidencyPolicy(
                Set.of(regions),
                false,
                ResidencyPolicy.CrossBorderTransfer.ALLOWED_WITH_SCC), null);
    }

    public static RegulusDataResidencyPlugin fromPolicy(ResidencyPolicy policy) {
        return new RegulusDataResidencyPlugin(policy, null);
    }

    /**
     * The region this deployment runs in, used when a call does not name one.
     *
     * @throws IllegalStateException if {@code region} is outside the allowlist
     */
    public RegulusDataResidencyPlugin withDeploymentRegion(String region) {
        return new RegulusDataResidencyPlugin(policy, region);
    }

    public ResidencyPolicy policy() { return policy; }
    public String deploymentRegion() { return deploymentRegion; }

    private boolean permits(String region) {
        return policy.allowedRegions().isEmpty() || policy.allowedRegions().contains(region);
    }

    public ControlDecision evaluate(CallContext ctx) {
        if (policy.allowedRegions().isEmpty()) return ControlDecision.ALLOW;
        String region = ctx.region() != null ? ctx.region() : deploymentRegion;
        if (region == null) {
            return ControlDecision.block(NAME, "residency_region_unknown",
                    "No processing region is known for this call. Set the " + RegulusState.REGION
                            + " session-state key or configure a deployment region.", CLAUSE);
        }
        if (!permits(region)) {
            return ControlDecision.block(NAME, "residency_violation",
                    "Region " + region + " is outside the allowlist "
                            + new TreeSet<>(policy.allowedRegions()) + ".", CLAUSE);
        }
        return ControlDecision.ALLOW;
    }

    // ── ADK callbacks ────────────────────────────────────────────────────────

    @Override
    public Maybe<Content> beforeAgentCallback(BaseAgent agent, CallbackContext callbackContext) {
        return Maybe.defer(() -> {
            CallContext ctx = AdkSupport.context(callbackContext);
            ControlDecision d = evaluate(ctx);
            if (d.isAllowed()) return Maybe.empty();
            String region = ctx.region() != null ? ctx.region() : deploymentRegion;
            AdkSupport.record(callbackContext.invocationContext(), ctx, "agent", agent.name(), d,
                    region == null ? Map.of() : Map.of("region", region));
            return Maybe.just(AdkSupport.refusalContent(d));
        });
    }
}
