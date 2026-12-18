package group.esploro.regulus.identity.service.mtls;

import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the mTLS client-certificate {@code IdentityAdapter}.
 *
 * <p>The mapping is opt-in: nothing is registered unless
 * {@code regulus.identity.mtls.enabled=true} and at least one rule is
 * configured.
 */
@ConfigurationProperties(prefix = "regulus.identity.mtls")
public class MtlsIdentityProperties {

    /** Whether the mTLS adapter and its servlet filter are registered. */
    private boolean enabled = false;

    /** Ordered mapping rules; the first match wins. */
    private List<Rule> rules = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<Rule> getRules() {
        return rules;
    }

    public void setRules(List<Rule> rules) {
        this.rules = rules == null ? new ArrayList<>() : rules;
    }

    /** One certificate-field-to-principal mapping rule. */
    public static class Rule {

        /** Certificate field: SUBJECT_CN, SUBJECT_DN, SAN_URI, SAN_DNS or SAN_EMAIL. */
        private String field;

        /** Regular expression with named groups {@code principal} and optional {@code tenant}. */
        private String pattern;

        /** Tenant id used when the pattern has no {@code tenant} named group. */
        private String tenantId;

        /** Jurisdiction recorded on the minted identity (EU, UK or EU_UK). */
        private Jurisdiction jurisdiction;

        /** Roles granted to the authenticated service principal. */
        private List<String> roles = new ArrayList<>();

        /** Principal type; defaults to SERVICE. */
        private Principal.PrincipalType principalType = Principal.PrincipalType.SERVICE;

        public String getField() {
            return field;
        }

        public void setField(String field) {
            this.field = field;
        }

        public String getPattern() {
            return pattern;
        }

        public void setPattern(String pattern) {
            this.pattern = pattern;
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

        public Principal.PrincipalType getPrincipalType() {
            return principalType;
        }

        public void setPrincipalType(Principal.PrincipalType principalType) {
            this.principalType = principalType;
        }
    }
}
