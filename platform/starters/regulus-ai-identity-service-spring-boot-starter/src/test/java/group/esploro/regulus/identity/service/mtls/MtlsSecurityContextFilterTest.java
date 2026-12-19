package group.esploro.regulus.identity.service.mtls;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.CertificateField;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.Rule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MtlsSecurityContextFilterTest {

    private static final String X509_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";

    @AfterEach
    void clearIdentity() {
        IdentityHolder.clear();
    }

    private static X509Certificate cert(String fileName) throws Exception {
        try (InputStream in = MtlsSecurityContextFilterTest.class.getResourceAsStream("/certs/" + fileName)) {
            assertThat(in).as("certificate resource %s", fileName).isNotNull();
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static MtlsIdentityAdapter spiffeAdapter() {
        return new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_URI,
                        "spiffe://acme-bank\\.internal/ns/(?<tenant>[^/]+)/sa/(?<principal>[^/]+)",
                        null, Jurisdiction.EU_UK, "regulus.killswitch.requester")));
    }

    @Test
    void bindsTheMtlsIdentityForTheRequestThreadAndClearsItAfterwards() throws Exception {
        MtlsSecurityContextFilter filter = new MtlsSecurityContextFilter(spiffeAdapter());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.setScheme("https");
        request.setAttribute(X509_ATTRIBUTE, new X509Certificate[]{cert("spiffe-agent.pem")});
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Identity> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> seenInChain.set(IdentityHolder.get().orElse(null)));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(seenInChain.get()).isNotNull();
        assertThat(seenInChain.get().principal().id()).isEqualTo("agent-runner");
        assertThat(seenInChain.get().claims().tenantId()).isEqualTo("risk");
        assertThat(seenInChain.get().provenance().adapterId()).isEqualTo("mtls");
        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void rejectsAnUnmappedCertificateWith401AndDoesNotRunTheChain() throws Exception {
        MtlsSecurityContextFilter filter = new MtlsSecurityContextFilter(spiffeAdapter());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.setAttribute(X509_ATTRIBUTE, new X509Certificate[]{cert("cn-reporting.pem")});
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("identity_rejected");
        assertThat(chainCalled).isFalse();
        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void passesThroughRequestsWithoutAClientCertificate() throws Exception {
        MtlsSecurityContextFilter filter = new MtlsSecurityContextFilter(spiffeAdapter());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertThat(chainCalled).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(IdentityHolder.get()).isEmpty();
    }

    @Test
    void leavesAnAlreadyBoundIdentityUntouched() throws Exception {
        MtlsSecurityContextFilter filter = new MtlsSecurityContextFilter(spiffeAdapter());
        Identity existing = new Identity(
                new group.esploro.regulus.identity.Principal("svc-existing", "svc-existing",
                        group.esploro.regulus.identity.Principal.PrincipalType.SERVICE),
                new group.esploro.regulus.identity.Claims("acme", Jurisdiction.UK, Set.of(), Set.of(),
                        Set.of(), java.util.Map.of()),
                new Identity.Provenance("workload", Instant.now(), null, null));
        IdentityHolder.set(existing);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agents/run");
        request.setAttribute(X509_ATTRIBUTE, new X509Certificate[]{cert("spiffe-agent.pem")});
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Identity> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> seenInChain.set(IdentityHolder.get().orElse(null)));

        assertThat(seenInChain.get()).isEqualTo(existing);
        assertThat(IdentityHolder.get()).contains(existing);
    }
}
