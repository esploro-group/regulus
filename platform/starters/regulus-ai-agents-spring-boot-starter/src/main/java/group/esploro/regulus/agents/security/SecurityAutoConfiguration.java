package group.esploro.regulus.agents.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Auto-configuration for security hardening.
 * Configures API key authentication, rate limiting, and mTLS.
 */
@AutoConfiguration
@EnableConfigurationProperties(SecurityProperties.class)
@ConditionalOnProperty(name = "regulus.ai.security.enabled", havingValue = "true", matchIfMissing = true)
public class SecurityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SecurityAutoConfiguration.class);

    // Paths that should be excluded from authentication
    private static final Set<String> DEFAULT_EXCLUDED_PATHS = Set.of(
        "/actuator/health",
        "/actuator/info",
        "/.well-known/*",
        "/error"
    );

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.oauth2.enabled", havingValue = "true")
    public JwtTokenValidator jwtTokenValidator(SecurityProperties properties) {
        log.info("Creating JWT token validator for provider: {}", properties.getOauth2().getProvider());
        return new JwtTokenValidator(properties.getOauth2());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.oauth2.enabled", havingValue = "true")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<OAuth2JwtFilter> oauth2JwtFilterRegistration(
            SecurityProperties properties, JwtTokenValidator tokenValidator) {

        Set<String> excludedPaths = new HashSet<>(DEFAULT_EXCLUDED_PATHS);

        OAuth2JwtFilter filter = new OAuth2JwtFilter(tokenValidator, excludedPaths);

        FilterRegistrationBean<OAuth2JwtFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5); // Before API key filter
        registration.setName("oauth2JwtFilter");

        log.info("Registered OAuth2 JWT filter for provider: {}", properties.getOauth2().getProvider());
        return registration;
    }

    /**
     * Default key store: the SHA-256 digests in {@code regulus.ai.security.api-key.keys}, plus the
     * deprecated plaintext {@code valid-keys}, which are hashed on load. Declare your own
     * {@link ApiKeyResolver} bean to check keys against another store.
     */
    @Bean
    @ConditionalOnMissingBean(ApiKeyResolver.class)
    @ConditionalOnProperty(name = "regulus.ai.security.api-key.enabled", havingValue = "true")
    @SuppressWarnings("deprecation")
    public HashedApiKeyStore hashedApiKeyStore(SecurityProperties properties) {
        SecurityProperties.ApiKeyConfig config = properties.getApiKey();
        List<String> legacy = config.getValidKeys();
        if (legacy != null && !legacy.isEmpty()) {
            log.warn("regulus.ai.security.api-key.valid-keys is deprecated and will be removed in a future "
                + "minor version: it puts plaintext keys in configuration. Configure "
                + "regulus.ai.security.api-key.keys with an id, the key's SHA-256 digest and its scopes "
                + "instead. The {} legacy key(s) are accepted with ids legacy-0.. and the admin scope.",
                legacy.size());
        }
        HashedApiKeyStore store = HashedApiKeyStore.from(config.getKeys(), legacy);
        if (store.size() == 0) {
            log.warn("API key authentication is enabled but no keys are configured; every request will be rejected");
        }
        return store;
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.api-key.enabled", havingValue = "true")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<ApiKeyFilter> apiKeyFilterRegistration(SecurityProperties properties,
                                                                         ApiKeyResolver apiKeyResolver) {
        SecurityProperties.ApiKeyConfig config = properties.getApiKey();

        Set<String> excludedPaths = new HashSet<>(DEFAULT_EXCLUDED_PATHS);

        ApiKeyFilter filter = new ApiKeyFilter(config.getHeaderName(), apiKeyResolver,
            config.getScopeRules(), excludedPaths, Clock.systemUTC());

        FilterRegistrationBean<ApiKeyFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("apiKeyFilter");

        log.info("Registered API key filter");
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.rate-limit.enabled", havingValue = "true")
    public RateLimiter rateLimiter(SecurityProperties properties) {
        SecurityProperties.RateLimitConfig config = properties.getRateLimit();
        return new RateLimiter(config.getRequestsPerSecond(), config.getBurstCapacity());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.rate-limit.enabled", havingValue = "true")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(
            SecurityProperties properties, RateLimiter rateLimiter) {

        SecurityProperties.RateLimitConfig config = properties.getRateLimit();
        String apiKeyHeader = properties.getApiKey().getHeaderName();

        RateLimitFilter filter = new RateLimitFilter(
            rateLimiter,
            config.isByClientIp(),
            config.isByClient(),
            apiKeyHeader
        );

        FilterRegistrationBean<RateLimitFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20); // After API key filter
        registration.setName("rateLimitFilter");

        log.info("Registered rate limit filter");
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "regulus.ai.security.mtls.enabled", havingValue = "true")
    public MtlsWebClientCustomizer mtlsWebClientCustomizer(SecurityProperties properties) {
        return new MtlsWebClientCustomizer(properties.getMtls());
    }

    @Bean
    @ConditionalOnProperty(name = "regulus.ai.security.mtls.enabled", havingValue = "true")
    public WebClient.Builder mtlsWebClientBuilder(MtlsWebClientCustomizer customizer) {
        log.info("Creating mTLS-enabled WebClient builder");
        return customizer.createBuilder();
    }

    /**
     * Masks the API keys and mTLS store passwords in Actuator's {@code env} and
     * {@code configprops} output, whatever the endpoint's {@code show-values} setting.
     * Active only when Actuator is on the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SanitizingFunction.class)
    static class SecretSanitizationConfiguration {

        @Bean
        public SanitizingFunction regulusSecuritySecretSanitizingFunction() {
            return new RegulusSecretSanitizingFunction();
        }
    }
}
