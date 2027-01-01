package group.esploro.regulus.adk.plugins;

import com.google.adk.plugins.Plugin;
import group.esploro.regulus.adk.plugins.guard.RegulusIdentityExpiryGuard;
import group.esploro.regulus.compliance.ComplianceProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;

/**
 * The Regulus plugins for one ADK {@code Runner}, in the order they must run.
 *
 * <pre>{@code
 * RegulusPlugins regulus = RegulusPlugins.builder(ComplianceProfiles.compose(List.of("uk-gdpr")))
 *     .auditSink(AuditSink.jsonl(Path.of("audit.jsonl")))
 *     .residency(RegulusDataResidencyPlugin.allow("europe-west2").withDeploymentRegion("europe-west2"))
 *     .build();
 * Runner runner = new InMemoryRunner(rootAgent, "my-app", regulus.asList());
 * }</pre>
 *
 * <h2>Order</h2>
 *
 * ADK runs plugin callbacks in list order and stops at the first one that returns a value; the
 * remaining plugins and the agent's own callback for that step are skipped. The order is
 * therefore part of the behaviour:
 *
 * <ol>
 *   <li>{@code regulus-audit}: observes only and never returns a value, so it sees every step.
 *       Every other control records its own blocks and redactions through it at the moment it
 *       decides, so a blocked call is audited even though later plugins never see it.</li>
 *   <li>{@code regulus-kill-switch}: a halted run stops before anything else happens.</li>
 *   <li>{@code regulus-identity-expiry}: an expired caller is refused before policy checks.</li>
 *   <li>{@code regulus-data-residency}: refuses an agent run outside the allowed regions.</li>
 *   <li>{@code regulus-policy}: profile guards on model and tool calls.</li>
 *   <li>{@code regulus-model-risk}: model and code-executor tiers.</li>
 *   <li>{@code regulus-privacy}: last before the model, so only calls that will go ahead are
 *       redacted; after the model it returns the redacted response, which is why it sits after
 *       the audit plugin.</li>
 *   <li>any plugins added with {@link Builder#add}, for example
 *       {@code RegulusGovernanceEvidencePlugin} or your own.</li>
 * </ol>
 *
 * The same sequence is used by {@link RegulusControlPlane}, which serves these controls to ADK
 * agents in other languages.
 */
public final class RegulusPlugins {

    /** Plugin names in the order {@link #asList()} returns them. */
    public static final List<String> ORDER = List.of(
            RegulusAuditPlugin.NAME,
            RegulusKillSwitchPlugin.NAME,
            RegulusIdentityExpiryGuard.NAME,
            RegulusDataResidencyPlugin.NAME,
            RegulusPolicyPlugin.NAME,
            RegulusModelRiskPlugin.NAME,
            RegulusPrivacyPlugin.NAME);

    private final ComplianceProfile profile;
    private final RegulusAuditPlugin audit;
    private final RegulusKillSwitchPlugin killSwitch;
    private final RegulusIdentityExpiryGuard identityExpiry;
    private final RegulusDataResidencyPlugin residency;
    private final RegulusPolicyPlugin policy;
    private final RegulusModelRiskPlugin modelRisk;
    private final RegulusPrivacyPlugin privacy;
    private final boolean auditAllows;
    private final BiPredicate<String, String> killSwitchOperators;
    private final List<Plugin> extra;

    private RegulusPlugins(Builder b) {
        this.profile = b.profile;
        this.audit = b.audit != null ? b.audit
                : RegulusAuditPlugin.forProfile(b.profile)
                        .toSink(b.auditSink == null ? AuditSink.stdout() : b.auditSink)
                        .policyDigest(b.policyDigest)
                        .build();
        this.killSwitch = b.killSwitch;
        this.identityExpiry = b.identityExpiry;
        this.residency = b.residency;
        this.policy = b.policy;
        this.modelRisk = b.modelRisk;
        this.privacy = b.privacy;
        this.auditAllows = b.auditAllows;
        this.killSwitchOperators = b.killSwitchOperators;
        this.extra = List.copyOf(b.extra);
    }

    /**
     * A builder with every control on: audit to stdout, an in-memory dual-control kill switch,
     * the identity-expiry guard, residency from the profile, the profile's policy guards, a
     * {@code STANDARD} model-risk ceiling and the default PII patterns. Replace a control with
     * its setter, or pass {@code null} to leave it out (audit cannot be left out).
     */
    public static Builder builder(ComplianceProfile profile) {
        return new Builder(profile);
    }

    /** The plugins in {@link #ORDER}, then any extra plugins. Pass this to the {@code Runner}. */
    public List<Plugin> asList() {
        List<Plugin> out = new ArrayList<>();
        out.add(audit);
        if (killSwitch != null) out.add(killSwitch);
        if (identityExpiry != null) out.add(identityExpiry);
        if (residency != null) out.add(residency);
        if (policy != null) out.add(policy);
        if (modelRisk != null) out.add(modelRisk);
        if (privacy != null) out.add(privacy);
        out.addAll(extra);
        return List.copyOf(out);
    }

    /** The same controls behind an ADK-free API, for {@code regulus-server}. */
    public RegulusControlPlane controlPlane() {
        return new RegulusControlPlane(this);
    }

    public ComplianceProfile profile() { return profile; }
    public RegulusAuditPlugin audit() { return audit; }
    public RegulusKillSwitchPlugin killSwitch() { return killSwitch; }
    public RegulusIdentityExpiryGuard identityExpiry() { return identityExpiry; }
    public RegulusDataResidencyPlugin residency() { return residency; }
    public RegulusPolicyPlugin policy() { return policy; }
    public RegulusModelRiskPlugin modelRisk() { return modelRisk; }
    public RegulusPrivacyPlugin privacy() { return privacy; }
    public boolean auditAllows() { return auditAllows; }

    /**
     * Decides whether an operator may change a kill switch scope, as {@code (operator, scope)}.
     * Allows everyone unless {@link Builder#killSwitchOperators} set something stricter.
     */
    public BiPredicate<String, String> killSwitchOperators() { return killSwitchOperators; }

    /** The default PII patterns, the same set the Spring Boot starter enables. */
    public static RegulusPrivacyPlugin defaultPrivacy() {
        return RegulusPrivacyPlugin.withPatterns(
                RegulusPrivacyPlugin.BuiltInPattern.NINO,
                RegulusPrivacyPlugin.BuiltInPattern.IBAN,
                RegulusPrivacyPlugin.BuiltInPattern.BIC,
                RegulusPrivacyPlugin.BuiltInPattern.SORT_CODE,
                RegulusPrivacyPlugin.BuiltInPattern.UK_ACCOUNT_NUMBER,
                RegulusPrivacyPlugin.BuiltInPattern.CARD_NUMBER,
                RegulusPrivacyPlugin.BuiltInPattern.UK_POSTCODE,
                RegulusPrivacyPlugin.BuiltInPattern.EMAIL
        ).build();
    }

    public static final class Builder {
        private final ComplianceProfile profile;
        private RegulusAuditPlugin audit;
        private AuditSink auditSink;
        private RegulusKillSwitchPlugin killSwitch = RegulusKillSwitchPlugin.dualControl();
        private RegulusIdentityExpiryGuard identityExpiry = new RegulusIdentityExpiryGuard();
        private RegulusDataResidencyPlugin residency;
        private RegulusPolicyPlugin policy;
        private RegulusModelRiskPlugin modelRisk = RegulusModelRiskPlugin.tier(RegulusModelRiskPlugin.Tier.STANDARD);
        private RegulusPrivacyPlugin privacy = defaultPrivacy();
        private boolean auditAllows;
        private BiPredicate<String, String> killSwitchOperators = (operator, scope) -> true;
        private String policyDigest;
        private final List<Plugin> extra = new ArrayList<>();

        private Builder(ComplianceProfile profile) {
            this.profile = Objects.requireNonNull(profile, "profile");
            this.residency = RegulusDataResidencyPlugin.fromPolicy(profile.residency());
            this.policy = RegulusPolicyPlugin.fromProfile(profile);
        }

        public Builder audit(RegulusAuditPlugin audit) { this.audit = Objects.requireNonNull(audit, "audit"); return this; }
        /** Shortcut for an audit plugin on this profile writing to {@code sink}. */
        public Builder auditSink(AuditSink sink) { this.auditSink = sink; return this; }
        public Builder killSwitch(RegulusKillSwitchPlugin p) { this.killSwitch = p; return this; }

        /**
         * Sets who may change the kill switch. The hook gets {@code (operator, scope)} and returns
         * whether that operator may activate, request the lifting of, or confirm the lifting of
         * that scope. The default allows every operator. A refused change is not applied and is
         * recorded as {@code KILL_SWITCH_UNAUTHORISED}.
         */
        public Builder killSwitchOperators(BiPredicate<String, String> allowed) {
            this.killSwitchOperators = Objects.requireNonNull(allowed, "allowed");
            return this;
        }
        public Builder identityExpiry(RegulusIdentityExpiryGuard p) { this.identityExpiry = p; return this; }
        public Builder residency(RegulusDataResidencyPlugin p) { this.residency = p; return this; }
        public Builder policy(RegulusPolicyPlugin p) { this.policy = p; return this; }
        public Builder modelRisk(RegulusModelRiskPlugin p) { this.modelRisk = p; return this; }
        public Builder privacy(RegulusPrivacyPlugin p) { this.privacy = p; return this; }
        /** Records successful checks as ALLOWED events when enabled. */
        public Builder auditAllows(boolean enabled) {
            this.auditAllows = enabled;
            return this;
        }

        /**
         * Records {@code digest} (for example of the policy files in use) as
         * {@code details.policy_digest} on every audited decision. Applies to the audit plugin this
         * builder creates; one passed to {@link #audit} carries its own.
         */
        public Builder policyDigest(String digest) {
            this.policyDigest = digest;
            return this;
        }

        /** Appends a plugin after the Regulus controls. */
        public Builder add(Plugin plugin) { extra.add(Objects.requireNonNull(plugin, "plugin")); return this; }

        public RegulusPlugins build() {
            if (audit != null && policyDigest != null) {
                throw new IllegalStateException(
                        "an audit plugin passed to audit(...) records its own policy digest: set it on that plugin");
            }
            return new RegulusPlugins(this);
        }
    }
}
