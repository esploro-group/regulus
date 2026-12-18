package group.esploro.regulus.identity.mtls;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.identity.spi.AuthenticationException;
import group.esploro.regulus.identity.spi.IdentityAdapter;
import group.esploro.regulus.identity.spi.RequestContext;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Maps a verified TLS client certificate to a Regulus {@link Identity}.
 *
 * <p>The adapter only trusts the certificate chain the servlet container (or
 * TLS terminator) verified for this connection and handed to the application
 * as a request attribute — it never reads a certificate forwarded in a
 * header. Callers must therefore enable client-certificate authentication on
 * the connector (or on the trusted proxy in front of it).
 *
 * <p>Mapping is rule based: each {@link Rule} selects a certificate field
 * ({@link CertificateField}) and a regular expression with a named group
 * {@code principal}; an optional named group {@code tenant} overrides the
 * rule's tenant. Rules are tried in order and the first field value that
 * matches wins. If no rule matches, authentication fails.
 */
public final class MtlsIdentityAdapter implements IdentityAdapter {

    public static final String ADAPTER_ID = "mtls";
    public static final int ORDER = 50;

    /** Certificate field a rule matches against. */
    public enum CertificateField {
        /** Common name(s) of the subject DN. */
        SUBJECT_CN,
        /** Full subject DN as an RFC 2253 string. */
        SUBJECT_DN,
        /** URI subject alternative names (for example a SPIFFE ID). */
        SAN_URI,
        /** DNS subject alternative names. */
        SAN_DNS,
        /** Email (rfc822Name) subject alternative names. */
        SAN_EMAIL
    }

    /**
     * One mapping rule.
     *
     * @param field         certificate field to match
     * @param pattern       regex; must contain a named group {@code principal}
     *                      and may contain {@code tenant} to take the tenant
     *                      from the certificate
     * @param tenantId      tenant to use when the pattern has no {@code tenant}
     *                      group; may be null only if the pattern captures it
     * @param jurisdiction  jurisdiction recorded on the caller's claims
     * @param roles         roles granted to the service principal
     * @param principalType principal type recorded on the identity; defaults to
     *                      {@link Principal.PrincipalType#SERVICE}
     */
    public record Rule(
            CertificateField field,
            Pattern pattern,
            String tenantId,
            Jurisdiction jurisdiction,
            Set<String> roles,
            Principal.PrincipalType principalType) {

        public Rule {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(pattern, "pattern");
            Objects.requireNonNull(jurisdiction, "jurisdiction");
            roles = roles == null ? Set.of() : Set.copyOf(roles);
            principalType = principalType == null ? Principal.PrincipalType.SERVICE : principalType;
        }

        public static Rule of(CertificateField field, String regex, String tenantId,
                              Jurisdiction jurisdiction, String... roles) {
            return new Rule(field, Pattern.compile(regex), tenantId, jurisdiction,
                    Set.of(roles), Principal.PrincipalType.SERVICE);
        }
    }

    private final List<Rule> rules;
    private final Clock clock;

    public MtlsIdentityAdapter(List<Rule> rules) {
        this(rules, Clock.systemUTC());
    }

    public MtlsIdentityAdapter(List<Rule> rules, Clock clock) {
        Objects.requireNonNull(rules, "rules");
        this.rules = List.copyOf(rules);
        if (this.rules.isEmpty()) {
            throw new IllegalArgumentException("at least one mTLS mapping rule is required");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String adapterId() {
        return ADAPTER_ID;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public boolean recognizes(RequestContext context) {
        return context != null
                && context.clientCerts().map(certs -> certs.length > 0).orElse(false);
    }

    @Override
    public Identity authenticate(RequestContext context) throws AuthenticationException {
        X509Certificate leaf = context.clientCerts()
                .filter(certs -> certs.length > 0)
                .map(certs -> certs[0])
                .orElseThrow(() -> new AuthenticationException(
                        "mTLS authentication requires a verified client certificate"));

        Instant now = clock.instant();
        checkValidity(leaf, now);

        for (Rule rule : rules) {
            List<String> candidates = valuesOf(leaf, rule.field());
            for (String candidate : candidates) {
                Matcher matcher = rule.pattern().matcher(candidate);
                if (matcher.matches()) {
                    return mint(leaf, rule, candidate, matcher, now);
                }
            }
        }
        throw new AuthenticationException(
                "No mTLS mapping rule matched the client certificate subject '"
                        + leaf.getSubjectX500Principal().getName() + "'");
    }

    private static Identity mint(X509Certificate certificate, Rule rule, String matchedValue,
                                 Matcher matcher, Instant now) throws AuthenticationException {
        String principalId = namedGroup(matcher, "principal");
        if (principalId == null) {
            throw new AuthenticationException(
                    "mTLS rule for " + rule.field() + " is missing the 'principal' capture group");
        }
        String tenant = tenantOrFallback(matcher, rule.tenantId());
        if (tenant == null) {
            throw new AuthenticationException(
                    "mTLS rule for " + rule.field() + " matched but produced no tenant id");
        }

        Map<String, String> extensions = new LinkedHashMap<>();
        extensions.put("mtls.subject", certificate.getSubjectX500Principal().getName());
        extensions.put("mtls.issuer", certificate.getIssuerX500Principal().getName());
        extensions.put("mtls.serial", certificate.getSerialNumber().toString(16));
        extensions.put("mtls.matched_field", rule.field().name());
        extensions.put("mtls.matched_value", matchedValue);

        Principal principal = new Principal(principalId, matchedValue, rule.principalType());
        Claims claims = new Claims(tenant, rule.jurisdiction(), Set.of(), rule.roles(), Set.of(), extensions);
        Identity.Provenance provenance = new Identity.Provenance(
                ADAPTER_ID,
                now,
                certificate.getNotAfter().toInstant(),
                certificate.getIssuerX500Principal().getName());
        return new Identity(principal, claims, provenance);
    }

    private static void checkValidity(X509Certificate certificate, Instant now) throws AuthenticationException {
        try {
            certificate.checkValidity(Date.from(now));
        } catch (CertificateExpiredException e) {
            throw new AuthenticationException("Client certificate expired at " + certificate.getNotAfter().toInstant(), e);
        } catch (CertificateNotYetValidException e) {
            throw new AuthenticationException("Client certificate is not valid before " + certificate.getNotBefore().toInstant(), e);
        }
    }

    private static List<String> valuesOf(X509Certificate certificate, CertificateField field)
            throws AuthenticationException {
        return switch (field) {
            case SUBJECT_DN -> List.of(certificate.getSubjectX500Principal().getName());
            case SUBJECT_CN -> commonNames(certificate);
            case SAN_URI -> sanValues(certificate, 6);
            case SAN_DNS -> sanValues(certificate, 2);
            case SAN_EMAIL -> sanValues(certificate, 1);
        };
    }

    private static List<String> commonNames(X509Certificate certificate) throws AuthenticationException {
        try {
            return new LdapName(certificate.getSubjectX500Principal().getName()).getRdns().stream()
                    .filter(rdn -> rdn.getType().equalsIgnoreCase("CN"))
                    .map(Rdn::getValue)
                    .map(Object::toString)
                    .collect(Collectors.toList());
        } catch (InvalidNameException e) {
            throw new AuthenticationException("Client certificate subject is not a valid DN", e);
        }
    }

    private static List<String> sanValues(X509Certificate certificate, int sanType)
            throws AuthenticationException {
        try {
            Collection<List<?>> sans = certificate.getSubjectAlternativeNames();
            if (sans == null) {
                return List.of();
            }
            return sans.stream()
                    .filter(entry -> entry.size() >= 2 && entry.get(0) instanceof Integer type && type == sanType)
                    .map(entry -> String.valueOf(entry.get(1)))
                    .collect(Collectors.toList());
        } catch (CertificateParsingException e) {
            throw new AuthenticationException("Client certificate subject alternative names cannot be parsed", e);
        }
    }

    private static String namedGroup(Matcher matcher, String name) {
        try {
            String value = matcher.group(name);
            return value == null || value.isBlank() ? null : value;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String tenantOrFallback(Matcher matcher, String fallback) {
        String captured = namedGroup(matcher, "tenant");
        return captured != null ? captured : (fallback == null || fallback.isBlank() ? null : fallback);
    }
}
