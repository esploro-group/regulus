package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Regulus controls of a {@link RegulusPlugins} set behind an ADK-free API. It runs the same
 * plugin instances, in the same order, and records to the same hash-chained audit trail as the
 * Java ADK plugins do; {@code regulus-server} exposes it over HTTP so ADK agents written in
 * Python, Go or TypeScript get identical decisions.
 *
 * <p>Each {@link #check} corresponds to one ADK callback:
 * <table>
 *   <caption>Phases</caption>
 *   <tr><th>Phase</th><th>ADK callback</th><th>Controls, in order</th></tr>
 *   <tr><td>{@code RUN}</td><td>before run</td><td>kill switch</td></tr>
 *   <tr><td>{@code AGENT}</td><td>before agent</td><td>kill switch, data residency</td></tr>
 *   <tr><td>{@code MODEL}</td><td>before model</td><td>kill switch, identity expiry, policy, model risk, privacy</td></tr>
 *   <tr><td>{@code TOOL}</td><td>before tool</td><td>kill switch, identity expiry, policy</td></tr>
 *   <tr><td>{@code MODEL_OUTPUT}</td><td>after model</td><td>privacy</td></tr>
 * </table>
 * The first control that does not allow decides; later ones are not consulted, exactly as in
 * an ADK {@code Runner}.
 */
public final class RegulusControlPlane {

    public enum Phase { RUN, AGENT, MODEL, TOOL, MODEL_OUTPUT }

    /** A human's answer to an earlier confirmation request for a tool call. */
    public enum Confirmation { NONE, CONFIRMED, DECLINED }

    /**
     * The result of one check.
     *
     * @param decision   what happens to the call
     * @param texts      the input texts after redaction (unchanged when nothing matched)
     * @param redactions matches replaced, by pattern name
     * @param audit      the last audit event this check recorded, or {@code null} if none
     */
    public record CheckResult(ControlDecision decision, List<String> texts, Map<String, Integer> redactions,
                              SealedAuditEvent audit) {}

    private final RegulusPlugins plugins;

    RegulusControlPlane(RegulusPlugins plugins) {
        this.plugins = plugins;
    }

    public RegulusPlugins plugins() { return plugins; }

    /** The kill-switch store, or {@code null} when the kill switch is not configured. */
    public KillSwitchStore killSwitchStore() {
        return plugins.killSwitch() == null ? null : plugins.killSwitch().store();
    }

    public AuditTrail trail() {
        return plugins.audit().trail();
    }

    /**
     * Runs the controls for one phase.
     *
     * @param phase        which ADK callback this stands in for
     * @param ctx          the call
     * @param target       agent name ({@code AGENT}), model id ({@code MODEL}, {@code MODEL_OUTPUT})
     *                     or tool name ({@code TOOL}); may be {@code null} for {@code RUN}
     * @param texts        text to redact ({@code MODEL}: prompt parts; {@code MODEL_OUTPUT}: response parts)
     * @param confirmation for {@code TOOL}: the human's answer to an earlier confirmation request
     */
    public CheckResult check(Phase phase, CallContext ctx, String target, List<String> texts,
                             Confirmation confirmation) {
        List<String> in = texts == null ? List.of() : texts;
        Recorder rec = new Recorder(ctx, phase.name().toLowerCase(), target);

        if (phase == Phase.MODEL_OUTPUT) {
            return redact(in, rec);
        }

        if (plugins.killSwitch() != null) {
            ControlDecision d = plugins.killSwitch().evaluate(ctx);
            if (!d.isAllowed()) return rec.refuse(d, Map.of(), in);
        }
        if (phase == Phase.RUN) return rec.allow(in);

        if (phase == Phase.AGENT) {
            if (plugins.residency() != null) {
                ControlDecision d = plugins.residency().evaluate(ctx);
                String region = ctx.region() != null ? ctx.region() : plugins.residency().deploymentRegion();
                if (!d.isAllowed()) return rec.refuse(d, region == null ? Map.of() : Map.of("region", region), in);
            }
            return rec.allow(in);
        }

        if (plugins.identityExpiry() != null) {
            ControlDecision d = plugins.identityExpiry().evaluate(ctx);
            if (!d.isAllowed()) return rec.refuse(d, Map.of(), in);
        }

        if (plugins.policy() != null) {
            ControlDecision d = plugins.policy().evaluate(ctx, phase == Phase.MODEL ? "model" : "tool", target);
            if (phase == Phase.TOOL && d.outcome() == ControlDecision.Outcome.REQUIRE_CONFIRMATION
                    && confirmation != null && confirmation != Confirmation.NONE) {
                boolean confirmed = confirmation == Confirmation.CONFIRMED;
                d = confirmed
                        ? ControlDecision.allow(d.control(), d.code(), "Confirmed by a human: " + d.reason(), d.clause())
                        : ControlDecision.block(d.control(), d.code(), "Declined by a human: " + d.reason(), d.clause());
                rec.record(d, Map.of("confirmation", confirmed ? "confirmed" : "declined"));
            }
            if (!d.isAllowed()) return rec.refuse(d, Map.of(), in);
        }

        if (phase == Phase.MODEL) {
            if (plugins.modelRisk() != null) {
                ControlDecision d = plugins.modelRisk().evaluateModel(ctx, target);
                if (d.control() != null) rec.record(d, plugins.modelRisk().details(target));
                if (!d.isAllowed()) return rec.result(d, in);
            }
            return redact(in, rec);
        }
        return rec.allow(in);
    }

    /** Records something the agent did (agent start, model call, tool call, error). */
    public SealedAuditEvent recordAction(CallContext ctx, AuditEvent.EventType type, String operation,
                                         String resource, AuditEvent.Outcome outcome, String message,
                                         Map<String, Object> details) {
        return trail().recordAction(ctx, type, operation, resource, outcome, message, details);
    }

    private CheckResult redact(List<String> in, Recorder rec) {
        if (plugins.privacy() == null || in.isEmpty()) return rec.allow(in);
        Redactor.Scope scope = plugins.privacy().redactor().newScope();
        List<String> out = new ArrayList<>(in.size());
        for (String t : in) out.add(scope.redact(t).text());
        Map<String, Integer> counts = scope.counts();
        if (!counts.isEmpty()) {
            rec.record(RegulusPrivacyPlugin.redactionDecision(counts), Map.of("redactions", counts));
        }
        return rec.allow(out, counts);
    }

    /** Records decisions for one check and remembers the last audit event. */
    private final class Recorder {
        private final CallContext ctx;
        private final String phase;
        private final String target;
        private SealedAuditEvent last;

        Recorder(CallContext ctx, String phase, String target) {
            this.ctx = ctx;
            this.phase = phase;
            this.target = target;
        }

        void record(ControlDecision d, Map<String, Object> extra) {
            last = plugins.audit().recordDecision(ctx, phase, target, d, new LinkedHashMap<>(extra));
        }

        CheckResult refuse(ControlDecision d, Map<String, Object> extra, List<String> in) {
            record(d, extra);
            return result(d, in);
        }

        CheckResult allow(List<String> in) {
            return allow(in, Map.of());
        }

        CheckResult allow(List<String> in, Map<String, Integer> redactions) {
            if (plugins.auditAllows()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("phase", phase);
                details.put("decision", "allow");

                last = trail().recordAction(
                        ctx,
                        AuditEvent.EventType.ALLOWED,
                        "decision." + phase,
                        target,
                        AuditEvent.Outcome.SUCCESS,
                        "Control check allowed",
                        details);
            }

            return new CheckResult(ControlDecision.ALLOW, List.copyOf(in), redactions, last);
        }

        CheckResult result(ControlDecision d, List<String> in) {
            return new CheckResult(d, List.copyOf(in), Map.of(), last);
        }
    }
}
