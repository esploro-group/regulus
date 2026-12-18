package group.esploro.regulus.identity.service.workload;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.identity.spi.AuthenticationException;
import group.esploro.regulus.identity.spi.RequestContext;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkloadIdentityAdapterTest {

    private static final String AUDIENCE = "https://agents.acme-bank.internal";
    private static final String EMAIL = "agent-runner@acme-bank.iam.gserviceaccount.com";
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";

    private static KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static JwtDecoder decoderFor(KeyPair keyPair) {
        return NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
    }

    private static String token(KeyPair keyPair, String issuer, Object audience, String email,
                                Object emailVerified, Instant issuedAt, Instant expiresAt) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("123456789012345678901")
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt));
        if (audience instanceof List<?> list) {
            claims.audience(list.stream().map(Object::toString).toList());
        } else if (audience != null) {
            claims.audience(audience.toString());
        }
        if (email != null) {
            claims.claim("email", email);
        }
        if (emailVerified != null) {
            claims.claim("email_verified", emailVerified);
        }
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(), claims.build());
        jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
        return jwt.serialize();
    }

    private static String validToken(KeyPair keyPair, Instant now) throws Exception {
        return token(keyPair, GOOGLE_ISSUER, AUDIENCE, EMAIL, true, now, now.plusSeconds(600));
    }

    private static WorkloadIdentityAdapter adapter(JwtDecoder decoder, Clock clock) {
        return new WorkloadIdentityAdapter(decoder, WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS,
                AUDIENCE, "acme-bank", Jurisdiction.UK, Set.of("regulus.killswitch.requester"), clock);
    }

    private static RequestContext bearer(String token) {
        return new RequestContext("https", Map.of("authorization", "Bearer " + token),
                Optional.empty(), Map.of());
    }

    @Test
    void mapsVerifiedGoogleServiceAccountTokenToServiceIdentity() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = now.plusSeconds(600);
        String token = token(keyPair, GOOGLE_ISSUER, List.of("other-aud", AUDIENCE), EMAIL, true,
                now, expiresAt);
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        Identity identity = adapter(decoderFor(keyPair), clock).authenticate(bearer(token));

        assertThat(identity.principal().id()).isEqualTo(EMAIL);
        assertThat(identity.principal().displayName()).isEqualTo(EMAIL);
        assertThat(identity.principal().type()).isEqualTo(Principal.PrincipalType.SERVICE);
        assertThat(identity.claims().tenantId()).isEqualTo("acme-bank");
        assertThat(identity.claims().jurisdiction()).isEqualTo(Jurisdiction.UK);
        assertThat(identity.claims().roles()).containsExactly("regulus.killswitch.requester");
        assertThat(identity.claims().extensions())
                .containsEntry("workload.email", EMAIL)
                .containsEntry("workload.issuer", GOOGLE_ISSUER)
                .containsEntry("workload.audience", AUDIENCE)
                .containsEntry("workload.subject", "123456789012345678901");
        assertThat(identity.provenance().adapterId()).isEqualTo("workload");
        assertThat(identity.provenance().mintedAt()).isEqualTo(now);
        assertThat(identity.provenance().tokenExpiry()).isEqualTo(expiresAt);
        assertThat(identity.provenance().tokenIssuer()).isEqualTo(GOOGLE_ISSUER);
    }

    @Test
    void acceptsTheShorterGoogleIssuerForm() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, "accounts.google.com", AUDIENCE, EMAIL, "true",
                now, now.plusSeconds(600));

        Identity identity = adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token));

        assertThat(identity.principal().id()).isEqualTo(EMAIL);
        assertThat(identity.provenance().tokenIssuer()).isEqualTo("accounts.google.com");
    }

    @Test
    void recognizesOnlyGoogleIssuedBearerTokens() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        WorkloadIdentityAdapter adapter = adapter(decoderFor(keyPair), Clock.systemUTC());

        assertThat(adapter.adapterId()).isEqualTo("workload");
        assertThat(adapter.order()).isEqualTo(75);
        assertThat(adapter.recognizes(bearer(validToken(keyPair, now)))).isTrue();
        assertThat(adapter.recognizes(bearer(token(keyPair, "https://idp.example", AUDIENCE, EMAIL,
                true, now, now.plusSeconds(600))))).isFalse();
        assertThat(adapter.recognizes(new RequestContext("https",
                Map.of("authorization", "Basic dXNlcjpwYXNz"), Optional.empty(), Map.of()))).isFalse();
        assertThat(adapter.recognizes(new RequestContext("https", Map.of(), Optional.empty(), Map.of())))
                .isFalse();
        assertThat(adapter.recognizes(bearer("not-a-jwt"))).isFalse();
        // Header lookup is case-insensitive.
        String token = validToken(keyPair, now);
        assertThat(adapter.recognizes(new RequestContext("https",
                Map.of("Authorization", "Bearer " + token), Optional.empty(), Map.of()))).isTrue();
    }

    @Test
    void rejectsATokenForAnotherAudience() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, GOOGLE_ISSUER, "https://other-service.example", EMAIL, true,
                now, now.plusSeconds(600));

        assertThatThrownBy(() -> adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("audience");
    }

    @Test
    void rejectsATokenFromAnUntrustedIssuer() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, "https://evil.example", AUDIENCE, EMAIL, true,
                now, now.plusSeconds(600));

        assertThatThrownBy(() -> adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("issuer is not allowed");
    }

    @Test
    void rejectsAnExpiredToken() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, GOOGLE_ISSUER, AUDIENCE, EMAIL, true,
                now.minusSeconds(600), now.minusSeconds(120));

        assertThatThrownBy(() -> adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("failed verification");
    }

    @Test
    void rejectsATokenSignedByAnotherKey() throws Exception {
        KeyPair trusted = rsaKeyPair();
        KeyPair attacker = rsaKeyPair();
        Instant now = Instant.now();
        String token = validToken(attacker, now);

        assertThatThrownBy(() -> adapter(decoderFor(trusted), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("failed verification");
    }

    @Test
    void rejectsATokenWithoutEmail() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, GOOGLE_ISSUER, AUDIENCE, null, true, now, now.plusSeconds(600));

        assertThatThrownBy(() -> adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("email");
    }

    @Test
    void rejectsATokenWhoseEmailIsNotVerified() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Instant now = Instant.now();
        String token = token(keyPair, GOOGLE_ISSUER, AUDIENCE, EMAIL, false, now, now.plusSeconds(600));

        assertThatThrownBy(() -> adapter(decoderFor(keyPair), Clock.systemUTC()).authenticate(bearer(token)))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("email is not verified");
    }

    @Test
    void rejectsARequestWithoutABearerToken() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        WorkloadIdentityAdapter adapter = adapter(decoderFor(keyPair), Clock.systemUTC());

        assertThatThrownBy(() -> adapter.authenticate(
                new RequestContext("https", Map.of(), Optional.empty(), Map.of())))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("Bearer");
        assertThatThrownBy(() -> adapter.authenticate(new RequestContext("https",
                Map.of("authorization", "Bearer tampered.token.value"), Optional.empty(), Map.of())))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("failed verification");
    }

    @Test
    void constructorRequiresConfiguration() throws Exception {
        JwtDecoder decoder = decoderFor(rsaKeyPair());

        assertThatThrownBy(() -> new WorkloadIdentityAdapter(decoder, Set.of(), AUDIENCE,
                "acme-bank", Jurisdiction.UK, Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("issuer");
        assertThatThrownBy(() -> new WorkloadIdentityAdapter(decoder,
                WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS, " ", "acme-bank",
                Jurisdiction.UK, Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("audience");
        assertThatThrownBy(() -> new WorkloadIdentityAdapter(decoder,
                WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS, AUDIENCE, null,
                Jurisdiction.UK, Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tenantId");
    }
}
