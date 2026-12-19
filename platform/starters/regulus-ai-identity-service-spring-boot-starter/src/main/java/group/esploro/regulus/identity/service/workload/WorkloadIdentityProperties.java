package group.esploro.regulus.identity.service.workload;

import group.esploro.regulus.identity.Jurisdiction;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the workload-identity adapter.
 *
 * <p>Opt-in: nothing is registered unless
 * {@code regulus.identity.workload.enabled=true}, and {@code audience},
 * {@code tenant-id} and {@code jurisdiction} are required when enabled.
 */
@ConfigurationProperties(prefix = "regulus.identity.workload")
public class WorkloadIdentityProperties {

    /** Whether the workload adapter and its servlet filter are registered. */
    private boolean enabled = false;

    /** Expected audience ({@code aud}) of the ID token, typically this service's URL. */
    private String audience;

    /** Tenant recorded on the minted identity. */
    private String tenantId;

    /** Jurisdiction recorded on the minted identity (EU, UK or EU_UK). */
    private Jurisdiction jurisdiction;

    /** Roles granted to the service account principal. */
    private List<String> roles = new ArrayList<>();

    /** Accepted issuers of the workload ID token. */
    private List<String> allowedIssuers = new ArrayList<>(WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS);

    /** JWKS endpoint URL used to verify the token signature. */
    private String jwkSetUri = WorkloadIdentityAdapter.DEFAULT_JWK_SET_URI;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAudience() {
        return audience;
    }

    public void setAudience(String audience) {
        this.audience = audience;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public Jurisdiction getJurisdiction() {
        return jurisdiction;
    }

    public void setJurisdiction(Jurisdiction jurisdiction) {
        this.jurisdiction = jurisdiction;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles == null ? new ArrayList<>() : roles;
    }

    public List<String> getAllowedIssuers() {
        return allowedIssuers;
    }

    public void setAllowedIssuers(List<String> allowedIssuers) {
        this.allowedIssuers = allowedIssuers == null ? new ArrayList<>() : allowedIssuers;
    }

    public String getJwkSetUri() {
        return jwkSetUri;
    }

    public void setJwkSetUri(String jwkSetUri) {
        this.jwkSetUri = jwkSetUri;
    }
}
