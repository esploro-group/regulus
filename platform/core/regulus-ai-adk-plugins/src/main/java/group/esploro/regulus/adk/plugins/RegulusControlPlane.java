package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
        return check(phase, ctx, target, texts, confirmation, Map.of());
    }

    /**
     * Runs the controls for one phase, with the tool arguments of a {@code tool} call exposed
     * to the policy as {@code when.args.<name>}.
     *
     * @param phase        which ADK callback this stands in for
     * @param ctx          the call
     * @param target       agent name ({@code AGENT}), model id ({@code MODEL}, {@code MODEL_OUTPUT})
     *                     or tool name ({@code TOOL}); may be {@code null} for {@code RUN}
     * @param texts        text to redact ({@code MODEL}: prompt parts; {@code MODEL_OUTPUT}: response parts)
     * @param confirmation for {@code TOOL}: the human's answer to an earlier confirmation request
     * @param args         tool arguments for {@code TOOL}; ignored for other phases. May be {@code null}.
     */
    public CheckResult check(Phase phase, CallContext ctx, String target, List<String> texts,
                             Confirmation confirmation, Map<String, Object> args) {
        List<String> in = texts == null ? List.of() : texts;
        Recorder rec = new Recorder(ctx, phase.name().toLowerCase(Locale.ROOT), target);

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
            Map<String, Object> policyArgs = phase == Phase.TOOL && args != null ? args : Map.of();
            ControlDecision d = plugins.policy().evaluate(ctx, phase == Phase.MODEL ? "model" : "tool", target,
                    policyArgs);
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

    /**
     * The result of a kill-switch change.
     *
     * @param scope               the scope that changed
     * @param active              whether the switch is active after the change
     * @param pendingConfirmation whether a deactivation is waiting for a second operator
     * @param audit               the sealed audit event that records the change
     */
    public record KillSwitchChange(String scope, boolean active, boolean pendingConfirmation,
                                   SealedAuditEvent audit) {}

    /**
     * A confirmation the kill-switch store refused (the same operator, or nothing pending). The
     * refusal is already on the audit chain as {@code KILL_SWITCH_CONFIRM_REJECTED}.
     */
    public static final class KillSwitchConfirmRejected extends RuntimeException {
        private final transient SealedAuditEvent audit;

        KillSwitchConfirmRejected(String message, SealedAuditEvent audit, Throwable cause) {
            super(message, cause);
            this.audit = audit;
        }

        /** The sealed {@code KILL_SWITCH_CONFIRM_REJECTED} event. */
        public SealedAuditEvent audit() { return audit; }
    }

    /**
     * A kill-switch change by an operator the {@link RegulusPlugins#killSwitchOperators() operator
     * hook} refused. Nothing was changed. The refusal is already on the audit chain as
     * {@code KILL_SWITCH_UNAUTHORISED}. The message never names the operator.
     */
    public static final class KillSwitchNotAuthorised extends RuntimeException {
        private final transient SealedAuditEvent audit;

        KillSwitchNotAuthorised(SealedAuditEvent audit) {
            super("The operator is not authorised to change this kill switch");
            this.audit = audit;
        }

        /** The sealed {@code KILL_SWITCH_UNAUTHORISED} event. */
        public SealedAuditEvent audit() { return audit; }
    }

    /**
     * Activates the kill switch for {@code scope} and records {@code KILL_SWITCH_ACTIVATED}.
     *
     * @param caller how the caller was authenticated, for example {@code shared_bearer_token};
     *               a label only, never a secret. May be {@code null}.
     * @throws IllegalStateException if the kill switch is not configured
     */
    public KillSwitchChange activateKillSwitch(String scope, String operator, String reason, String caller) {
        KillSwitchStore store = requireKillSwitchStore();
        requireAuthorised("activate", scope, operator, reason, caller);
        store.activate(scope, operator, reason);
        SealedAuditEvent event = recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_ACTIVATED, "activate",
                AuditEvent.Outcome.SUCCESS, scope, operator, reason, caller, reason);
        return new KillSwitchChange(scope, store.isActive(scope), false, event);
    }

    /**
     * Asks to lift the kill switch for {@code scope}. With a dual-control store this records
     * {@code KILL_SWITCH_DEACTIVATE_REQUESTED} and waits for a second operator; with a store
     * that applies it at once, it records {@code KILL_SWITCH_DEACTIVATED}.
     *
     * @param caller as for {@link #activateKillSwitch}
     * @throws IllegalStateException if the kill switch is not configured
     */
    public KillSwitchChange requestKillSwitchDeactivation(String scope, String operator, String reason,
                                                          String caller) {
        KillSwitchStore store = requireKillSwitchStore();
        requireAuthorised("deactivate", scope, operator, reason, caller);
        boolean applied = store.requestDeactivate(scope, operator, reason);
        SealedAuditEvent event = applied
                ? recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_DEACTIVATED, "deactivate",
                        AuditEvent.Outcome.SUCCESS, scope, operator, reason, caller, reason)
                : recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_DEACTIVATE_REQUESTED, "deactivate",
                        AuditEvent.Outcome.PARTIAL, scope, operator, reason, caller, reason);
        return new KillSwitchChange(scope, store.isActive(scope), !applied, event);
    }

    /**
     * Confirms a pending deactivation and records {@code KILL_SWITCH_DEACTIVATED}. If the store
     * refuses (the same operator, or nothing pending), records {@code KILL_SWITCH_CONFIRM_REJECTED}
     * with outcome {@code BLOCKED} and throws.
     *
     * @param caller as for {@link #activateKillSwitch}
     * @throws KillSwitchConfirmRejected if the store refused the confirmation
     * @throws IllegalStateException     if the kill switch is not configured
     */
    public KillSwitchChange confirmKillSwitchDeactivation(String scope, String operator, String caller) {
        KillSwitchStore store = requireKillSwitchStore();
        requireAuthorised("confirm", scope, operator, null, caller);
        try {
            store.confirmDeactivate(scope, operator);
        } catch (IllegalStateException e) {
            SealedAuditEvent event = recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_CONFIRM_REJECTED, "confirm",
                    AuditEvent.Outcome.BLOCKED, scope, operator, null, caller, e.getMessage());
            throw new KillSwitchConfirmRejected(e.getMessage(), event, e);
        }
        SealedAuditEvent event = recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_DEACTIVATED, "confirm",
                AuditEvent.Outcome.SUCCESS, scope, operator, null, caller, null);
        return new KillSwitchChange(scope, store.isActive(scope), false, event);
    }

    private void requireAuthorised(String action, String scope, String operator, String reason,
                                   String caller) {
        if (plugins.killSwitchOperators().test(operator, scope)) return;
        SealedAuditEvent event = recordKillSwitch(AuditEvent.EventType.KILL_SWITCH_UNAUTHORISED, action,
                AuditEvent.Outcome.BLOCKED, scope, operator, reason, caller, "Operator not authorised");
        throw new KillSwitchNotAuthorised(event);
    }

    private KillSwitchStore requireKillSwitchStore() {
        KillSwitchStore store = killSwitchStore();
        if (store == null) throw new IllegalStateException("The kill switch is not configured");
        return store;
    }

    private SealedAuditEvent recordKillSwitch(AuditEvent.EventType type, String action, AuditEvent.Outcome outcome,
                                              String scope, String operator, String reason, String caller,
                                              String message) {
        Map<String, Object> details = new HashMap<>();
        details.put("scope", scope);
        details.put("operator", operator);
        details.put("reason", reason);
        details.put("caller", caller);
        return trail().recordAction(null, type, "kill_switch." + action, scope, outcome, message, details);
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
