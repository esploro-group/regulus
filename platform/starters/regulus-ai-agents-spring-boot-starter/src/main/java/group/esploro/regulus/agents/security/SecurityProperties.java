package group.esploro.regulus.agents.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.DeprecatedConfigurationProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties for security hardening.
 * Supports OAuth2, mTLS, and API key authentication.
 */
@ConfigurationProperties(prefix = "regulus.ai.security")
public class SecurityProperties {

    /**
     * Whether security is enabled.
     */
    private boolean enabled = true;

    /**
     * OAuth2 configuration.
     */
    private OAuth2Config oauth2 = new OAuth2Config();

    /**
     * mTLS configuration.
     */
    private MtlsConfig mtls = new MtlsConfig();

    /**
     * API key configuration.
     */
    private ApiKeyConfig apiKey = new ApiKeyConfig();

    /**
     * Rate limiting configuration.
     */
    private RateLimitConfig rateLimit = new RateLimitConfig();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public OAuth2Config getOauth2() {
        return oauth2;
    }

    public void setOauth2(OAuth2Config oauth2) {
        this.oauth2 = oauth2;
    }

    public MtlsConfig getMtls() {
        return mtls;
    }

    public void setMtls(MtlsConfig mtls) {
        this.mtls = mtls;
    }

    public ApiKeyConfig getApiKey() {
        return apiKey;
    }

    public void setApiKey(ApiKeyConfig apiKey) {
        this.apiKey = apiKey;
    }

    public RateLimitConfig getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimitConfig rateLimit) {
        this.rateLimit = rateLimit;
    }

    public static class OAuth2Config {
        /**
         * Whether OAuth2 is enabled.
         */
        private boolean enabled = false;

        /**
         * OAuth2 provider type (google, azure, okta, generic).
         */
        private String provider = "google";

        /**
         * OAuth2 issuer URI.
         * For GCP: https://accounts.google.com
         */
        private String issuerUri = "https://accounts.google.com";

        /**
         * OAuth2 audience (your GCP project or service account).
         */
        private String audience;

        /**
         * Required scopes for access.
         */
        private List<String> requiredScopes = List.of();

        /**
         * JWKS URI for token validation.
         * For GCP: https://www.googleapis.com/oauth2/v3/certs
         */
        private String jwksUri = "https://www.googleapis.com/oauth2/v3/certs";

        /**
         * GCP-specific configuration.
         */
        private GcpConfig gcp = new GcpConfig();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getIssuerUri() {
            return issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri;
        }

        public String getAudience() {
            return audience;
        }

        public void setAudience(String audience) {
            this.audience = audience;
        }

        public List<String> getRequiredScopes() {
            return requiredScopes;
        }

        public void setRequiredScopes(List<String> requiredScopes) {
            this.requiredScopes = requiredScopes;
        }

        public String getJwksUri() {
            return jwksUri;
        }

        public void setJwksUri(String jwksUri) {
            this.jwksUri = jwksUri;
        }

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public GcpConfig getGcp() {
            return gcp;
        }

        public void setGcp(GcpConfig gcp) {
            this.gcp = gcp;
        }
    }

    /**
     * GCP IAM specific configuration.
     */
    public static class GcpConfig {
        /**
         * GCP project ID.
         */
        private String projectId;

        /**
         * Allowed service accounts (email format).
         */
        private List<String> allowedServiceAccounts = List.of();

        /**
         * Whether to validate service account claims.
         */
        private boolean validateServiceAccount = true;

        /**
         * Required IAM roles (optional).
         */
        private List<String> requiredRoles = List.of();

        public String getProjectId() {
            return projectId;
        }

        public void setProjectId(String projectId) {
            this.projectId = projectId;
        }

        public List<String> getAllowedServiceAccounts() {
            return allowedServiceAccounts;
        }

        public void setAllowedServiceAccounts(List<String> allowedServiceAccounts) {
            this.allowedServiceAccounts = allowedServiceAccounts;
        }

        public boolean isValidateServiceAccount() {
            return validateServiceAccount;
        }

        public void setValidateServiceAccount(boolean validateServiceAccount) {
            this.validateServiceAccount = validateServiceAccount;
        }

        public List<String> getRequiredRoles() {
            return requiredRoles;
        }

        public void setRequiredRoles(List<String> requiredRoles) {
            this.requiredRoles = requiredRoles;
        }
    }

    public static class MtlsConfig {
        /**
         * Whether mTLS is enabled.
         */
        private boolean enabled = false;

        /**
         * Path to trust store.
         */
        private String trustStorePath;

        /**
         * Trust store password.
         */
        private String trustStorePassword;

        /**
         * Trust store type (JKS, PKCS12).
         */
        private String trustStoreType = "PKCS12";

        /**
         * Path to key store.
         */
        private String keyStorePath;

        /**
         * Key store password.
         */
        private String keyStorePassword;

        /**
         * Key store type (JKS, PKCS12).
         */
        private String keyStoreType = "PKCS12";

        /**
         * Whether to require client certificate.
         */
        private boolean requireClientCert = false;

        /**
         * Allowed client certificate CNs.
         */
        private List<String> allowedClientCns = List.of();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTrustStorePath() {
            return trustStorePath;
        }

        public void setTrustStorePath(String trustStorePath) {
            this.trustStorePath = trustStorePath;
        }

        public String getTrustStorePassword() {
            return trustStorePassword;
        }

        public void setTrustStorePassword(String trustStorePassword) {
            this.trustStorePassword = trustStorePassword;
        }

        public String getTrustStoreType() {
            return trustStoreType;
        }

        public void setTrustStoreType(String trustStoreType) {
            this.trustStoreType = trustStoreType;
        }

        public String getKeyStorePath() {
            return keyStorePath;
        }

        public void setKeyStorePath(String keyStorePath) {
            this.keyStorePath = keyStorePath;
        }

        public String getKeyStorePassword() {
            return keyStorePassword;
        }

        public void setKeyStorePassword(String keyStorePassword) {
            this.keyStorePassword = keyStorePassword;
        }

        public String getKeyStoreType() {
            return keyStoreType;
        }

        public void setKeyStoreType(String keyStoreType) {
            this.keyStoreType = keyStoreType;
        }

        public boolean isRequireClientCert() {
            return requireClientCert;
        }

        public void setRequireClientCert(boolean requireClientCert) {
            this.requireClientCert = requireClientCert;
        }

        public List<String> getAllowedClientCns() {
            return allowedClientCns;
        }

        public void setAllowedClientCns(List<String> allowedClientCns) {
            this.allowedClientCns = allowedClientCns;
        }
    }

    public static class ApiKeyConfig {
        /**
         * Whether API key authentication is enabled.
         */
        private boolean enabled = false;

        /**
         * Header name for API key.
         */
        private String headerName = "X-API-Key";

        /**
         * Accepted API keys, each with an id, the SHA-256 digest of the key (never the key
         * itself), its scopes and an optional expiry.
         */
        private List<ApiKeyEntry> keys = new ArrayList<>();

        /**
         * Which scope each path needs, as Ant-style patterns; the first matching rule wins.
         * Paths no rule matches need a valid key but no particular scope. Setting this list
         * replaces the defaults.
         */
        private List<ScopeRule> scopeRules = new ArrayList<>(List.of(
                new ScopeRule("/mcp/**", "mcp:invoke"),
                new ScopeRule("/a2a/**", "a2a:invoke"),
                new ScopeRule("/tasks", "a2a:invoke"),
                new ScopeRule("/actuator/**", ApiKeyPrincipal.ADMIN_SCOPE)));

        /**
         * Accepted API keys in plaintext.
         *
         * @deprecated use {@link #keys} with SHA-256 digests. Still accepted for one minor
         * version: each key is hashed on load and gets the id {@code legacy-<index>} and the
         * {@code admin} scope, and a warning is logged at start-up.
         */
        @Deprecated
        private List<String> validKeys = List.of();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getHeaderName() {
            return headerName;
        }

        public void setHeaderName(String headerName) {
            this.headerName = headerName;
        }

        public List<ApiKeyEntry> getKeys() {
            return keys;
        }

        public void setKeys(List<ApiKeyEntry> keys) {
            this.keys = keys;
        }

        public List<ScopeRule> getScopeRules() {
            return scopeRules;
        }

        public void setScopeRules(List<ScopeRule> scopeRules) {
            this.scopeRules = scopeRules;
        }

        /**
         * @deprecated use {@link #getKeys()}.
         */
        @Deprecated
        @DeprecatedConfigurationProperty(replacement = "regulus.ai.security.api-key.keys",
                reason = "Plaintext keys in configuration; configure SHA-256 digests instead")
        public List<String> getValidKeys() {
            return validKeys;
        }

        /**
         * @deprecated use {@link #setKeys(List)}.
         */
        @Deprecated
        public void setValidKeys(List<String> validKeys) {
            this.validKeys = validKeys;
        }
    }

    /**
     * One accepted API key.
     */
    public static class ApiKeyEntry {
        /**
         * Identifier of the key's holder. Appears in logs and audit events in place of the key.
         */
        private String id;

        /**
         * Lowercase or uppercase hex SHA-256 of the key (UTF-8), 64 characters.
         */
        private String sha256;

        /**
         * Scopes granted to the key, for example {@code mcp:invoke}, {@code a2a:invoke} or
         * {@code admin} (which grants every scope).
         */
        private List<String> scopes = new ArrayList<>();

        /**
         * When the key stops working (ISO-8601 instant). Unset means no expiry.
         */
        private Instant expiresAt;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getSha256() {
            return sha256;
        }

        public void setSha256(String sha256) {
            this.sha256 = sha256;
        }

        public List<String> getScopes() {
            return scopes;
        }

        public void setScopes(List<String> scopes) {
            this.scopes = scopes;
        }

        public Instant getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    /**
     * Scope needed for requests whose path matches an Ant-style pattern.
     */
    public static class ScopeRule {
        /**
         * Ant-style path pattern, for example {@code /mcp/**}.
         */
        private String path;

        /**
         * Scope a key needs for matching paths.
         */
        private String scope;

        public ScopeRule() {
        }

        public ScopeRule(String path, String scope) {
            this.path = path;
            this.scope = scope;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public String getScope() {
            return scope;
        }

        public void setScope(String scope) {
            this.scope = scope;
        }
    }

    public static class RateLimitConfig {
        /**
         * Whether rate limiting is enabled.
         */
        private boolean enabled = false;

        /**
         * Requests per second limit.
         */
        private int requestsPerSecond = 100;

        /**
         * Burst capacity.
         */
        private int burstCapacity = 200;

        /**
         * Rate limit by client IP.
         */
        private boolean byClientIp = true;

        /**
         * Rate limit by API key or OAuth client.
         */
        private boolean byClient = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getRequestsPerSecond() {
            return requestsPerSecond;
        }

        public void setRequestsPerSecond(int requestsPerSecond) {
            this.requestsPerSecond = requestsPerSecond;
        }

        public int getBurstCapacity() {
            return burstCapacity;
        }

        public void setBurstCapacity(int burstCapacity) {
            this.burstCapacity = burstCapacity;
        }

        public boolean isByClientIp() {
            return byClientIp;
        }

        public void setByClientIp(boolean byClientIp) {
            this.byClientIp = byClientIp;
        }

        public boolean isByClient() {
            return byClient;
        }

        public void setByClient(boolean byClient) {
            this.byClient = byClient;
        }
    }
}
