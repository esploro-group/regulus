package group.esploro.regulus.observability.config;

import group.esploro.regulus.identity.crypto.KeyProvider;
import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.observability.audit.integrity.AuditChain;
import group.esploro.regulus.observability.audit.integrity.ChainHead;
import group.esploro.regulus.observability.audit.integrity.ChainHeadStore;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.metrics.AiMetrics;
import group.esploro.regulus.observability.tracing.AiTracing;
import io.micrometer.core.instrument.MeterRegistry;

import java.lang.management.ManagementFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration for observability components.
 */
@AutoConfiguration
@EnableConfigurationProperties(ObservabilityProperties.class)
@ConditionalOnProperty(name = "regulus.ai.observability.enabled", havingValue = "true", matchIfMissing = true)
public class ObservabilityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnProperty(name = "regulus.ai.observability.metrics.enabled", havingValue = "true", matchIfMissing = true)
    public AiMetrics aiMetrics(MeterRegistry registry) {
        log.info("Creating AiMetrics with Micrometer registry");
        return new AiMetrics(registry);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "io.opentelemetry.api.trace.Tracer")
    @ConditionalOnProperty(name = "regulus.ai.observability.tracing.enabled", havingValue = "true", matchIfMissing = true)
    public AiTracing aiTracing() {
        log.info("Creating AiTracing with OpenTelemetry");
        return new AiTracing();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.observability.audit.integrity.enabled", havingValue = "true")
    public AuditChain auditChain(ObservabilityProperties properties,
                                 ObjectProvider<KeyProvider> keyProviders,
                                 ObjectProvider<ChainHeadStore> headStores) {
        KeyProvider provider = keyProviders.getIfAvailable();
        String chainId = chainId(properties.getAudit().getIntegrity());
        ChainHeadStore headStore = headStores.getIfAvailable();
        ChainHead head = headStore == null ? null : headStore.findHead(chainId).orElse(null);
        log.info("Audit integrity enabled — chain '{}' ({}), signing {}",
                chainId,
                head == null ? "starting at genesis" : "resuming at index " + head.nextIndex(),
                provider == null ? "disabled" : "enabled");
        return new HashChainAuditChain(chainId, head, provider);
    }

    private static String chainId(ObservabilityProperties.IntegrityConfig integrity) {
        String configured = integrity.getChainId();
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        // Unique per process unless the operator configures a stable chain id,
        // so two replicas never contend for the same chain by accident.
        return "regulus-" + ManagementFactory.getRuntimeMXBean().getName();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.observability.audit.enabled", havingValue = "true", matchIfMissing = true)
    public AuditLogger auditLogger(ObservabilityProperties properties,
                                   ObjectProvider<AuditChain> chains,
                                   ObjectProvider<AuditLogger.RejectionHandler> rejectionHandlers) {
        log.info("Creating AuditLogger with sink: {}", properties.getAudit().getSink());
        AuditChain chain = chains.getIfAvailable();
        AuditLogger logger = new AuditLogger(chain);

        rejectionHandlers.orderedStream().forEach(logger::addRejectionHandler);

        // Add Kafka sink if configured
        if ("kafka".equals(properties.getAudit().getSink()) ||
            "both".equals(properties.getAudit().getSink())) {
            log.info("Kafka audit sink configured - will be initialized when Kafka is available");
        }

        return logger;
    }
}
