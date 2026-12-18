package group.esploro.regulus.identity.oidc;

import group.esploro.regulus.identity.spi.IdentityAdapter;
import group.esploro.regulus.identity.spi.OrderedIdentityAdapters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;

/**
 * Registers the reference {@link OidcIdentityAdapter} and the
 * {@link OidcSecurityContextFilter} when Spring Security's OAuth2 resource
 * server classes are on the runtime classpath.
 *
 * <p>Tenants who want a bespoke claim mapping can register their own
 * {@link IdentityAdapter} bean: it is ordered alongside the reference
 * adapter and the filter delegates to the first adapter that recognizes
 * each request.
 *
 * <p>When several {@link IdentityAdapter} beans are registered (for example
 * the mTLS and workload adapters from
 * {@code regulus-ai-identity-service-spring-boot-starter}), the filter
 * delegates to an {@link OrderedIdentityAdapters} so the lowest
 * {@link IdentityAdapter#order()} that recognizes the request wins and the
 * minted identity keeps that adapter's provenance.
 */
@AutoConfiguration
@ConditionalOnClass(JwtAuthenticationToken.class)
@ConditionalOnProperty(name = "regulus.identity.oidc.enabled", havingValue = "true", matchIfMissing = true)
public class OidcIdentityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OidcIdentityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(OidcIdentityAdapter.class)
    public OidcIdentityAdapter oidcIdentityAdapter() {
        log.info("Registering Regulus OidcIdentityAdapter (JwtAuthenticationToken → Identity)");
        return new OidcIdentityAdapter();
    }

    @Bean
    @ConditionalOnMissingBean
    public OidcSecurityContextFilter oidcSecurityContextFilter(ObjectProvider<IdentityAdapter> adapters) {
        List<IdentityAdapter> registered = adapters.orderedStream().toList();
        IdentityAdapter delegate = registered.size() == 1
                ? registered.get(0)
                : new OrderedIdentityAdapters(registered);
        return new OidcSecurityContextFilter(delegate);
    }
}
