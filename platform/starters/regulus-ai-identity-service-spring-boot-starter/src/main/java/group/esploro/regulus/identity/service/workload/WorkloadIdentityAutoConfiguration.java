package group.esploro.regulus.identity.service.workload;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.util.Set;

/**
 * Registers {@link WorkloadIdentityAdapter} and its servlet filter from the
 * {@code regulus.identity.workload.*} configuration. Opt-in via
 * {@code regulus.identity.workload.enabled=true}.
 *
 * <p>The verification {@link JwtDecoder} is created privately and is not
 * exposed as a bean, so it does not interfere with an application's own
 * Spring Security resource-server decoder.
 */
@AutoConfiguration
@ConditionalOnClass({JwtDecoder.class, NimbusJwtDecoder.class})
@ConditionalOnProperty(prefix = "regulus.identity.workload", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(WorkloadIdentityProperties.class)
public class WorkloadIdentityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(WorkloadIdentityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public WorkloadIdentityAdapter workloadIdentityAdapter(WorkloadIdentityProperties properties) {
        if (properties.getTenantId() == null || properties.getTenantId().isBlank()) {
            throw new IllegalStateException("regulus.identity.workload.tenant-id is required");
        }
        if (properties.getJurisdiction() == null) {
            throw new IllegalStateException(
                    "regulus.identity.workload.jurisdiction is required (EU, UK or EU_UK)");
        }
        JwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.getJwkSetUri()).build();
        log.info("Registering Regulus WorkloadIdentityAdapter (audience={}, issuer(s)={})",
                properties.getAudience(), properties.getAllowedIssuers());
        return new WorkloadIdentityAdapter(
                decoder,
                Set.copyOf(properties.getAllowedIssuers()),
                properties.getAudience(),
                properties.getTenantId(),
                properties.getJurisdiction(),
                Set.copyOf(properties.getRoles()));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "jakarta.servlet.Filter")
    public WorkloadSecurityContextFilter workloadSecurityContextFilter(WorkloadIdentityAdapter adapter) {
        return new WorkloadSecurityContextFilter(adapter);
    }
}
