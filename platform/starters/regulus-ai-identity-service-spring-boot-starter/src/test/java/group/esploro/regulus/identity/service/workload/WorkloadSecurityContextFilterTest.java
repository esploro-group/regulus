package group.esploro.regulus.identity.service.workload;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class WorkloadSecurityContextFilterTest {

    private static final String EMAIL = "agent-runner@acme-bank.iam.gserviceaccount.com";

    @AfterEach
    void clearIdentity() {
        IdentityHolder.clear();
    }

    private static KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static JwtDecoder decoderFor(KeyPair keyPair) {
        return NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
    }

    private static String token(KeyPair keyPair, String issuer, String audience, Instant now)
            throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(),
                new JWTClaimsSet.Builder()
                        .issuer(issuer)
                        .audience(audience)
                        .subject("123456789012345678901")
                        .claim("email", EMAIL)
                        .claim("email_verified", true)
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(600)))
                        .build());
        jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
        return jwt.serialize();
    }

    private static WorkloadIdentityAdapter adapter(KeyPair keyPair) {
        return new WorkloadIdentityAdapter(decoderFor(keyPair),
                WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS, "https://agents.acme-bank.internal",
                "acme-bank", Jurisdiction.UK, Set.of("regulus.killswitch.requester"));
    }

    @Test
    void bindsTheServiceIdentityForTheRequestThreadAndClearsItAfterwards() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        WorkloadIdentityAdapter adapter = adapter(keyPair);
        WorkloadSecurityContextFilter filter = new WorkloadSecurityContextFilter(adapter);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.setScheme("https");
        request.addHeader("Authorization", "Bearer " + token(keyPair, "https://accounts.google.com",
                "https://agents.acme-bank.internal", Instant.now()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Identity> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> seenInChain.set(IdentityHolder.get().orElse(null)));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(seenInChain.get()).isNotNull();
        assertThat(seenInChain.get().principal().id()).isEqualTo(EMAIL);
        assertThat(seenInChain.get().principal().type()).isEqualTo(Principal.PrincipalType.SERVICE);
        assertThat(seenInChain.get().provenance().adapterId()).isEqualTo("workload");
        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void rejectsATamperedTokenWith401AndDoesNotRunTheChain() throws Exception {
        KeyPair trusted = rsaKeyPair();
        KeyPair attacker = rsaKeyPair();
        WorkloadSecurityContextFilter filter = new WorkloadSecurityContextFilter(adapter(trusted));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.setScheme("https");
        request.addHeader("Authorization", "Bearer " + token(attacker, "https://accounts.google.com",
                "https://agents.acme-bank.internal", Instant.now()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("identity_rejected");
        assertThat(chainCalled).isFalse();
        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void passesThroughTokensThatAreNotGoogleWorkloadTokens() throws Exception {
        KeyPair keyPair = rsaKeyPair();
        WorkloadSecurityContextFilter filter = new WorkloadSecurityContextFilter(adapter(keyPair));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.addHeader("Authorization", "Bearer " + token(keyPair, "https://idp.example",
                "https://agents.acme-bank.internal", Instant.now()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Identity> seenInChain = new AtomicReference<>();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> {
            chainCalled.set(true);
            seenInChain.set(IdentityHolder.get().orElse(null));
        });

        assertThat(chainCalled).isTrue();
        assertThat(seenInChain.get()).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void leavesAnAlreadyBoundIdentityUntouched() throws Exception {
        Identity bound = new Identity(
                new Principal("svc-existing", "svc-existing", Principal.PrincipalType.SERVICE),
                new Claims("acme", Jurisdiction.UK, Set.of(), Set.of(), Set.of(), Map.of()),
                new Identity.Provenance("mtls", Instant.now(), null, null));
        IdentityHolder.set(bound);
        WorkloadSecurityContextFilter filter = new WorkloadSecurityContextFilter(adapter(rsaKeyPair()));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Identity> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> seenInChain.set(IdentityHolder.get().orElse(null)));

        assertThat(seenInChain.get()).isEqualTo(bound);
        assertThat(IdentityHolder.get()).contains(bound);
    }
}
