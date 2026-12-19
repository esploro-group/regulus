package group.esploro.regulus.identity.service.workload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.identity.spi.AuthenticationException;
import group.esploro.regulus.identity.spi.IdentityAdapter;
import group.esploro.regulus.identity.spi.RequestContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Maps a Google-signed workload identity token to a service
 * {@link Identity}.
 *
 * <p>The token is a JWT presented as {@code Authorization: Bearer <token>}.
 * {@link #recognizes(RequestContext)} peeks at the unverified {@code iss}
 * claim only to route the request: the token is decoded and verified
 * (signature, expiry and not-before) by the configured {@link JwtDecoder}
 * before any claim is trusted, then the issuer, audience, email and
 * {@code email_verified} claims are checked. Any failure throws
 * {@link AuthenticationException}.
 *
 * <p>The principal id is the service-account email claim (for example
 * {@code agent-runner@acme-bank.iam.gserviceaccount.com}); the principal type
 * is {@link Principal.PrincipalType#SERVICE}, so this identity cannot satisfy
 * a human-only dual-control approval unless explicitly configured to.
 *
 * <p>The default {@link JwtDecoder} points at Google's published keys
 * ({@value #DEFAULT_JWK_SET_URI}); tests supply a decoder bound to a locally
 * generated public key.
 */
public final class WorkloadIdentityAdapter implements IdentityAdapter {

    public static final String ADAPTER_ID = "workload";
    public static final int ORDER = 75;

    /** Google's published JWKS for ID tokens. */
    public static final String DEFAULT_JWK_SET_URI = "https://www.googleapis.com/oauth2/v3/certs";

    /** Issuers of Google-signed ID tokens. */
    public static final Set<String> DEFAULT_ALLOWED_ISSUERS =
            Set.of("https://accounts.google.com", "accounts.google.com");

    private static final String AUTHORIZATION = "authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final ObjectMapper mapper = new ObjectMapper();
    private final JwtDecoder decoder;
    private final Set<String> allowedIssuers;
    private final String audience;
    private final String tenantId;
    private final Jurisdiction jurisdiction;
    private final Set<String> roles;
    private final Clock clock;

    public WorkloadIdentityAdapter(JwtDecoder decoder, Set<String> allowedIssuers, String audience,
                                   String tenantId, Jurisdiction jurisdiction, Set<String> roles) {
        this(decoder, allowedIssuers, audience, tenantId, jurisdiction, roles, Clock.systemUTC());
    }

    public WorkloadIdentityAdapter(JwtDecoder decoder, Set<String> allowedIssuers, String audience,
                                   String tenantId, Jurisdiction jurisdiction, Set<String> roles,
                                   Clock clock) {
        this.decoder = Objects.requireNonNull(decoder, "decoder");
        this.allowedIssuers = Set.copyOf(Objects.requireNonNull(allowedIssuers, "allowedIssuers"));
        if (this.allowedIssuers.isEmpty()) {
            throw new IllegalArgumentException("at least one allowed issuer is required");
        }
        if (audience == null || audience.isBlank()) {
            throw new IllegalArgumentException("audience is required");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        this.audience = audience.trim();
        this.tenantId = tenantId.trim();
        this.jurisdiction = Objects.requireNonNull(jurisdiction, "jurisdiction");
        this.roles = roles == null ? Set.of() : Set.copyOf(roles);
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

    /**
     * True when the request carries a bearer token whose unverified issuer is
     * one of the configured Google issuers. This only routes the request to
     * this adapter; {@link #authenticate(RequestContext)} verifies it.
     */
    @Override
    public boolean recognizes(RequestContext context) {
        String token = bearerToken(context);
        if (token == null) {
            return false;
        }
        String issuer = unverifiedIssuer(token);
        return issuer != null && allowedIssuers.contains(issuer);
    }

    @Override
    public Identity authenticate(RequestContext context) throws AuthenticationException {
        String token = bearerToken(context);
        if (token == null) {
            throw new AuthenticationException(
                    "Workload identity requires an 'Authorization: Bearer <token>' header");
        }

        Jwt jwt = decode(token);
        String issuer = jwt.getClaimAsString("iss");
        if (issuer == null || !allowedIssuers.contains(issuer)) {
            throw new AuthenticationException("Workload ID token issuer is not allowed: " + issuer);
        }
        List<String> tokenAudience = jwt.getAudience();
        if (tokenAudience == null || !tokenAudience.contains(audience)) {
            throw new AuthenticationException(
                    "Workload ID token audience does not contain '" + audience + "'");
        }
        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) {
            throw new AuthenticationException(
                    "Workload ID token has no 'email' claim to map to a service principal");
        }
        if (Boolean.FALSE.equals(emailVerified(jwt))) {
            throw new AuthenticationException("Workload ID token email is not verified");
        }

        Principal principal = new Principal(email.trim(), email.trim(), Principal.PrincipalType.SERVICE);

        Map<String, String> extensions = new LinkedHashMap<>();
        extensions.put("workload.email", email.trim());
        extensions.put("workload.issuer", issuer);
        extensions.put("workload.audience", audience);
        String subject = jwt.getSubject();
        if (subject != null && !subject.isBlank()) {
            extensions.put("workload.subject", subject);
        }

        Claims claims = new Claims(tenantId, jurisdiction, Set.of(), roles, Set.of(), extensions);
        Identity.Provenance provenance = new Identity.Provenance(
                ADAPTER_ID, clock.instant(), jwt.getExpiresAt(), issuer);
        return new Identity(principal, claims, provenance);
    }

    private Jwt decode(String token) throws AuthenticationException {
        try {
            return decoder.decode(token);
        } catch (JwtException e) {
            throw new AuthenticationException("Workload ID token failed verification: " + e.getMessage(), e);
        }
    }

    private String unverifiedIssuer(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode issuer = mapper.readTree(payload).get("iss");
            return issuer != null && issuer.isTextual() ? issuer.textValue() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String bearerToken(RequestContext context) {
        if (context == null) {
            return null;
        }
        String header = context.headers().get(AUTHORIZATION);
        if (header == null) {
            for (Map.Entry<String, String> entry : context.headers().entrySet()) {
                if (AUTHORIZATION.equalsIgnoreCase(entry.getKey())) {
                    header = entry.getValue();
                    break;
                }
            }
        }
        if (header == null) {
            return null;
        }
        String trimmed = header.trim();
        if (trimmed.length() <= BEARER_PREFIX.length()
                || !trimmed.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = trimmed.substring(BEARER_PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }

    private static Boolean emailVerified(Jwt jwt) {
        Object value = jwt.getClaim("email_verified");
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text) {
            return Boolean.valueOf(text);
        }
        return null;
    }
}
