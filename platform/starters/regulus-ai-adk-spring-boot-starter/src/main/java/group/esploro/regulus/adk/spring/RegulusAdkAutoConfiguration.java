package group.esploro.regulus.adk.spring;

import com.google.adk.agents.BaseAgent;
import com.google.adk.artifacts.BaseArtifactService;
import com.google.adk.artifacts.InMemoryArtifactService;
import com.google.adk.memory.BaseMemoryService;
import com.google.adk.runner.Runner;
import com.google.adk.sessions.BaseSessionService;
import com.google.adk.sessions.InMemorySessionService;
import group.esploro.regulus.adk.plugins.AuditSink;
import group.esploro.regulus.adk.plugins.RegulusAuditPlugin;
import group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin;
import group.esploro.regulus.adk.plugins.RegulusGovernanceEvidencePlugin;
import group.esploro.regulus.adk.plugins.RegulusKillSwitchPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.adk.plugins.RegulusPolicyPlugin;
import group.esploro.regulus.adk.plugins.RegulusPrivacyPlugin;
import group.esploro.regulus.adk.plugins.guard.RegulusIdentityExpiryGuard;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.compliance.ResidencyPolicy;
import group.esploro.regulus.governance.GovernanceFramework;
import group.esploro.regulus.governance.GovernanceFrameworks;
import group.esploro.regulus.grc.AdapterHealthCheck;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.adapter.MetricStreamAdapter;
import group.esploro.regulus.grc.adapter.OneTrustAiGovernanceAdapter;
import group.esploro.regulus.grc.adapter.ServiceNowIrmAdapter;
import group.esploro.regulus.grc.adapter.StdoutAdapter;
import group.esploro.regulus.grc.adapter.WebhookAdapter;
import group.esploro.regulus.grc.delivery.FileEvidenceOutbox;
import group.esploro.regulus.grc.delivery.ReliableEvidenceDelivery;
import group.esploro.regulus.grc.delivery.RetryPolicy;
import group.esploro.regulus.adk.plugins.GrcDeadLetterAudit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Wires the Regulus ADK plugin suite into a Spring Boot application based on
 * {@link RegulusAdkProperties}. Each bean is {@code @ConditionalOnMissingBean}
 * so the user can override any single piece without losing the rest.
 *
 * <p>The plugins are collected, in the order documented on {@link RegulusPlugins}, into a
 * {@link RegulusPlugins} bean. If the application defines a {@link BaseAgent} bean and no
 * {@link Runner} bean, this configuration also creates the {@code Runner} with the plugins
 * registered, using the application's {@link BaseSessionService}, {@link BaseArtifactService} and
 * {@link BaseMemoryService} beans when present and in-memory services otherwise. Applications
 * that build their own {@code Runner} pass {@code regulusPlugins.asList()} to it.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RegulusAdkProperties.class)
public class RegulusAdkAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ComplianceProfile regulusComplianceProfile(RegulusAdkProperties props) {
        if (props.getCompliance().getProfiles().isEmpty()) {
            throw new IllegalStateException(
                    "regulus.compliance.profiles must declare at least one profile. " +
                    "Known profiles: " + ComplianceProfiles.all().keySet());
        }
        return ComplianceProfiles.compose(props.getCompliance().getProfiles());
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusPolicyPlugin regulusPolicyPlugin(ComplianceProfile profile) {
        return RegulusPolicyPlugin.fromProfile(profile);
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusPrivacyPlugin regulusPrivacyPlugin() {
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

    @Bean
    @ConditionalOnMissingBean
    public AuditSink regulusAuditSink(RegulusAdkProperties props) {
        RegulusAdkProperties.Audit audit = props.getAdk().getAudit();
        return switch (audit.getSink()) {
            case "kafka" -> AuditSink.kafka(audit.getKafkaTopic());
            case "jsonl" -> AuditSink.jsonl(Path.of(audit.getFile()));
            default      -> AuditSink.stdout();
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusAuditPlugin regulusAuditPlugin(ComplianceProfile profile, AuditSink sink) {
        return RegulusAuditPlugin.forProfile(profile).toSink(sink).build();
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusKillSwitchPlugin regulusKillSwitchPlugin(RegulusAdkProperties props) {
        if (!props.getAdk().getKillSwitch().isEnabled()) return null;
        return RegulusKillSwitchPlugin.dualControl();
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusDataResidencyPlugin regulusDataResidencyPlugin(RegulusAdkProperties props,
                                                                 ComplianceProfile profile) {
        Set<String> allowed = props.getAdk().getResidency().getAllowedRegions().isEmpty()
                ? profile.residency().allowedRegions()
                : Set.copyOf(props.getAdk().getResidency().getAllowedRegions());
        boolean cmek = props.getAdk().getResidency().isRequireCmek() || profile.residency().requireCmek();
        RegulusDataResidencyPlugin plugin = RegulusDataResidencyPlugin.fromPolicy(new ResidencyPolicy(
                allowed, cmek, profile.residency().crossBorderTransfer()));
        // The session service's location is the deployment region; one outside the allowlist
        // stops the application from starting (fail-closed).
        String location = props.getAdk().getSessionService().getLocation();
        return location == null || location.isBlank() ? plugin : plugin.withDeploymentRegion(location);
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusModelRiskPlugin regulusModelRiskPlugin(RegulusAdkProperties props) {
        RegulusModelRiskPlugin.Tier tier =
                RegulusModelRiskPlugin.Tier.valueOf(props.getAdk().getModelRisk().getTenantTier());
        return RegulusModelRiskPlugin.tier(tier);
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusIdentityExpiryGuard regulusIdentityExpiryGuard() {
        return new RegulusIdentityExpiryGuard();
    }

    /** All Regulus plugins, in the order documented on {@link RegulusPlugins}. */
    @Bean
    @ConditionalOnMissingBean
    public RegulusPlugins regulusPlugins(ComplianceProfile profile,
                                         RegulusAuditPlugin audit,
                                         ObjectProvider<RegulusKillSwitchPlugin> killSwitch,
                                         ObjectProvider<RegulusIdentityExpiryGuard> identityExpiry,
                                         ObjectProvider<RegulusDataResidencyPlugin> residency,
                                         ObjectProvider<RegulusPolicyPlugin> policy,
                                         ObjectProvider<RegulusModelRiskPlugin> modelRisk,
                                         ObjectProvider<RegulusPrivacyPlugin> privacy,
                                         ObjectProvider<RegulusGovernanceEvidencePlugin> governance) {
        RegulusPlugins.Builder b = RegulusPlugins.builder(profile)
                .audit(audit)
                .killSwitch(killSwitch.getIfAvailable())
                .identityExpiry(identityExpiry.getIfAvailable())
                .residency(residency.getIfAvailable())
                .policy(policy.getIfAvailable())
                .modelRisk(modelRisk.getIfAvailable())
                .privacy(privacy.getIfAvailable());
        RegulusGovernanceEvidencePlugin evidence = governance.getIfAvailable();
        if (evidence != null) b.add(evidence);
        return b.build();
    }

    /**
     * An ADK {@code Runner} for the application's agent with the Regulus plugins registered.
     * Created only when the application defines a {@link BaseAgent} bean and no {@link Runner}.
     */
    @Bean
    @ConditionalOnBean(BaseAgent.class)
    @ConditionalOnMissingBean(Runner.class)
    public Runner regulusAdkRunner(BaseAgent agent,
                                   RegulusPlugins plugins,
                                   RegulusAdkProperties props,
                                   ObjectProvider<BaseSessionService> sessions,
                                   ObjectProvider<BaseArtifactService> artifacts,
                                   ObjectProvider<BaseMemoryService> memory) {
        Runner.Builder b = Runner.builder()
                .agent(agent)
                .appName(props.getAdk().getName())
                .sessionService(sessions.getIfAvailable(InMemorySessionService::new))
                .artifactService(artifacts.getIfAvailable(InMemoryArtifactService::new))
                .plugins(plugins.asList());
        BaseMemoryService m = memory.getIfAvailable();
        if (m != null) b.memoryService(m);
        return b.build();
    }

    // ──────────────────────────────────────────────────────────────────
    // Governance + GRC wiring (opt-in)
    // ──────────────────────────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean
    public GovernanceFramework regulusGovernanceFramework(RegulusAdkProperties props) {
        if (props.getGovernance().getFrameworks().isEmpty()) {
            return null; // Governance is voluntary; absence is valid.
        }
        return GovernanceFrameworks.compose(props.getGovernance().getFrameworks());
    }

    @Bean
    @ConditionalOnMissingBean
    public List<GrcEvidenceAdapter> regulusGrcAdapters(RegulusAdkProperties props,
                                                       ObjectProvider<AuditSink> auditSink) {
        List<GrcEvidenceAdapter> adapters = new ArrayList<>();
        RegulusAdkProperties.Grc grc = props.getGrc();

        if (grc.isStdout()) {
            adapters.add(new StdoutAdapter());
        }

        if (grc.getServicenowIrm().isEnabled()) {
            RegulusAdkProperties.Grc.ServiceNow s = grc.getServicenowIrm();
            URI base = URI.create(s.getBaseUri());
            if (s.getBearerToken() != null && !s.getBearerToken().isBlank()) {
                adapters.add(new ServiceNowIrmAdapter(base, s.getBearerToken(), null));
            } else {
                adapters.add(new ServiceNowIrmAdapter(base, s.getUsername(), s.getPassword(), null));
            }
        }

        if (grc.getOnetrustAiGov().isEnabled()) {
            RegulusAdkProperties.Grc.OneTrust o = grc.getOnetrustAiGov();
            adapters.add(new OneTrustAiGovernanceAdapter(
                    URI.create(o.getBaseUri()), o.getApiKey(), null));
        }

        if (grc.getMetricstream().isEnabled()) {
            RegulusAdkProperties.Grc.MetricStream m = grc.getMetricstream();
            adapters.add(new MetricStreamAdapter(
                    URI.create(m.getBaseUri()), m.getAuthToken(), m.getIntakeAppName(), null));
        }

        if (grc.getWebhook().isEnabled()) {
            RegulusAdkProperties.Grc.Webhook w = grc.getWebhook();
            byte[] hmacKey = HexFormat.of().parseHex(w.getHmacKeyHex());
            adapters.add(new WebhookAdapter(URI.create(w.getEndpoint()), hmacKey));
        }

        if (!adapters.isEmpty()) {
            AdapterHealthCheck.verify(adapters);
        }
        return withReliableDelivery(adapters, grc, auditSink);
    }

    /**
     * When {@code regulus.grc.outbox-dir} is set, each adapter is wrapped in a
     * {@link ReliableEvidenceDelivery}: evidence is persisted before the first attempt, transient
     * failures are retried with backoff, and entries that exhaust the retry cap land in the
     * dead-letter state and raise a {@code grc-evidence-dead-lettered} audit event.
     */
    private static List<GrcEvidenceAdapter> withReliableDelivery(List<GrcEvidenceAdapter> adapters,
                                                                 RegulusAdkProperties.Grc grc,
                                                                 ObjectProvider<AuditSink> auditSink) {
        String outboxDir = grc.getOutboxDir();
        if (outboxDir == null || outboxDir.isBlank()) {
            return adapters;
        }
        Path root = Path.of(outboxDir);
        AuditSink sink = auditSink.getIfAvailable();
        return adapters.stream()
                .<GrcEvidenceAdapter>map(adapter -> {
                    ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                            adapter,
                            new FileEvidenceOutbox(root.resolve(adapter.vendorId())),
                            RetryPolicy.defaults(),
                            Clock.systemUTC(),
                            sink == null ? null : new GrcDeadLetterAudit(adapter.vendorId(), sink));
                    delivery.start(grc.getOutboxDrainInterval());
                    return delivery;
                })
                .toList();
    }

    /** Stops the background outbox drains of the wrapped adapters when the context closes. */
    @Bean
    @ConditionalOnMissingBean(name = "regulusGrcOutboxLifecycle")
    public DisposableBean regulusGrcOutboxLifecycle(List<GrcEvidenceAdapter> adapters) {
        return () -> adapters.stream()
                .filter(ReliableEvidenceDelivery.class::isInstance)
                .map(ReliableEvidenceDelivery.class::cast)
                .forEach(ReliableEvidenceDelivery::close);
    }

    @Bean
    @ConditionalOnMissingBean
    public RegulusGovernanceEvidencePlugin regulusGovernanceEvidencePlugin(
            ObjectProvider<GovernanceFramework> frameworkProvider,
            List<GrcEvidenceAdapter> adapters,
            AuditSink auditSink) {
        // Governance is optional: with no frameworks configured the framework bean is null.
        GovernanceFramework framework = frameworkProvider.getIfAvailable();
        if (framework == null || adapters.isEmpty()) {
            return null; // No governance configured + no adapters => no plugin.
        }
        return RegulusGovernanceEvidencePlugin.forFramework(framework, adapters, auditSink);
    }

    // ──────────────────────────────────────────────────────────────────
    // Secret masking in Actuator (optional: only when Actuator is present)
    // ──────────────────────────────────────────────────────────────────

    /**
     * Masks the GRC credentials in Actuator's {@code env} and {@code configprops} output,
     * whatever the endpoint's {@code show-values} setting. Active only when Actuator is on
     * the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SanitizingFunction.class)
    static class SecretSanitizationConfiguration {

        @Bean
        public SanitizingFunction regulusGrcSecretSanitizingFunction() {
            return new RegulusSecretSanitizingFunction();
        }
    }
}
