package group.esploro.regulus.identity.service.mtls;

import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.CertificateField;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Registers {@link MtlsIdentityAdapter} and its servlet filter from the
 * {@code regulus.identity.mtls.*} configuration. Opt-in via
 * {@code regulus.identity.mtls.enabled=true}.
 */
@AutoConfiguration
@ConditionalOnClass(MtlsIdentityAdapter.class)
@ConditionalOnProperty(prefix = "regulus.identity.mtls", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(MtlsIdentityProperties.class)
public class MtlsIdentityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MtlsIdentityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public MtlsIdentityAdapter mtlsIdentityAdapter(MtlsIdentityProperties properties) {
        List<Rule> rules = properties.getRules().stream()
                .map(MtlsIdentityAutoConfiguration::toRule)
                .toList();
        log.info("Registering Regulus MtlsIdentityAdapter with {} mapping rule(s)", rules.size());
        return new MtlsIdentityAdapter(rules);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "jakarta.servlet.Filter")
    public MtlsSecurityContextFilter mtlsSecurityContextFilter(MtlsIdentityAdapter adapter) {
        return new MtlsSecurityContextFilter(adapter);
    }

    private static Rule toRule(MtlsIdentityProperties.Rule rule) {
        CertificateField field = parseField(rule.getField());
        String pattern = requireText(rule.getPattern(), "pattern");
        if (rule.getJurisdiction() == null) {
            throw new IllegalStateException(
                    "regulus.identity.mtls.rules[].jurisdiction is required (EU, UK or EU_UK)");
        }
        Set<String> roles = rule.getRoles() == null ? Set.of() : Set.copyOf(rule.getRoles());
        Principal.PrincipalType principalType = rule.getPrincipalType() == null
                ? Principal.PrincipalType.SERVICE
                : rule.getPrincipalType();
        return new Rule(field, Pattern.compile(pattern), blankToNull(rule.getTenantId()),
                rule.getJurisdiction(), roles, principalType);
    }

    private static CertificateField parseField(String raw) {
        String value = requireText(raw, "field");
        try {
            return CertificateField.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "Unsupported regulus.identity.mtls.rules[].field '" + raw
                            + "' (expected SUBJECT_CN, SUBJECT_DN, SAN_URI, SAN_DNS or SAN_EMAIL)", e);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("regulus.identity.mtls.rules[]. " + name + " is required");
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
