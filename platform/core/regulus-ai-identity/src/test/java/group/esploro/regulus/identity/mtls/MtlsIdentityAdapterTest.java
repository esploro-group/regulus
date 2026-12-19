package group.esploro.regulus.identity.mtls;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.CertificateField;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter.Rule;
import group.esploro.regulus.identity.spi.AuthenticationException;
import group.esploro.regulus.identity.spi.RequestContext;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MtlsIdentityAdapterTest {

    private static final Instant NOW = Instant.now();
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static X509Certificate cert(String fileName) throws Exception {
        try (InputStream in = MtlsIdentityAdapterTest.class.getResourceAsStream("/certs/" + fileName)) {
            assertThat(in).as("certificate resource %s", fileName).isNotNull();
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static RequestContext withCertificate(X509Certificate certificate) {
        return new RequestContext("https", Map.of(), Optional.of(new X509Certificate[]{certificate}), Map.of());
    }

    @Test
    void mapsSpiffeUriToServiceIdentityWithCapturedTenant() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_URI,
                        "spiffe://acme-bank\\.internal/ns/(?<tenant>[^/]+)/sa/(?<principal>[^/]+)",
                        null, Jurisdiction.EU_UK, "regulus.killswitch.requester")), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(cert("spiffe-agent.pem")));

        assertThat(identity.principal().id()).isEqualTo("agent-runner");
        assertThat(identity.principal().type()).isEqualTo(Principal.PrincipalType.SERVICE);
        assertThat(identity.principal().displayName())
                .isEqualTo("spiffe://acme-bank.internal/ns/risk/sa/agent-runner");
        assertThat(identity.claims().tenantId()).isEqualTo("risk");
        assertThat(identity.claims().jurisdiction()).isEqualTo(Jurisdiction.EU_UK);
        assertThat(identity.claims().roles()).containsExactly("regulus.killswitch.requester");
        assertThat(identity.provenance().adapterId()).isEqualTo("mtls");
        assertThat(identity.provenance().mintedAt()).isEqualTo(NOW);
    }

    @Test
    void usesConfiguredTenantWhenThePatternHasNoTenantGroup() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_URI,
                        "spiffe://acme-bank\\.internal/ns/[^/]+/sa/(?<principal>[^/]+)",
                        "acme-bank", Jurisdiction.EU)), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(cert("spiffe-agent.pem")));

        assertThat(identity.principal().id()).isEqualTo("agent-runner");
        assertThat(identity.claims().tenantId()).isEqualTo("acme-bank");
        assertThat(identity.claims().jurisdiction()).isEqualTo(Jurisdiction.EU);
    }

    @Test
    void fallsBackToSubjectCommonNameAndCarriesCertificateProvenance() throws Exception {
        X509Certificate certificate = cert("cn-reporting.pem");
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_URI, "spiffe://.*", "unused", Jurisdiction.UK),
                Rule.of(CertificateField.SUBJECT_CN, "(?<principal>svc-[a-z]+)", "acme-bank",
                        Jurisdiction.UK, "reporter")), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(certificate));

        assertThat(identity.principal().id()).isEqualTo("svc-reporting");
        assertThat(identity.principal().displayName()).isEqualTo("svc-reporting");
        assertThat(identity.claims().tenantId()).isEqualTo("acme-bank");
        assertThat(identity.claims().roles()).containsExactly("reporter");
        assertThat(identity.provenance().tokenExpiry()).isEqualTo(certificate.getNotAfter().toInstant());
        assertThat(identity.provenance().tokenIssuer())
                .isEqualTo(certificate.getIssuerX500Principal().getName());
        assertThat(identity.claims().extensions())
                .containsEntry("mtls.matched_field", "SUBJECT_CN")
                .containsEntry("mtls.matched_value", "svc-reporting")
                .containsEntry("mtls.serial", certificate.getSerialNumber().toString(16))
                .containsKey("mtls.subject");
    }

    @Test
    void matchesDnsSubjectAlternativeName() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_DNS, "(?<principal>worker-\\d+)\\..+", "acme-bank",
                        Jurisdiction.UK)), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(cert("san-dns-worker.pem")));

        assertThat(identity.principal().id()).isEqualTo("worker-7");
        assertThat(identity.claims().tenantId()).isEqualTo("acme-bank");
    }

    @Test
    void matchesEmailSubjectAlternativeName() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_EMAIL, "(?<principal>[a-z-]+)@acme-bank\\.internal",
                        "acme-bank", Jurisdiction.UK)), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(cert("spiffe-agent.pem")));

        assertThat(identity.principal().id()).isEqualTo("agent-runner");
    }

    @Test
    void matchesFullSubjectDn() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_DN, "CN=(?<principal>[^,]+).*", "acme-bank",
                        Jurisdiction.UK)), CLOCK);

        Identity identity = adapter.authenticate(withCertificate(cert("cn-reporting.pem")));

        assertThat(identity.principal().id()).isEqualTo("svc-reporting");
    }

    @Test
    void recognizesRequestsWithAClientCertificate() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_CN, "(?<principal>.+)", "acme-bank", Jurisdiction.UK)));

        assertThat(adapter.recognizes(withCertificate(cert("cn-reporting.pem")))).isTrue();
        assertThat(adapter.recognizes(new RequestContext("https", Map.of(), Optional.empty(), Map.of()))).isFalse();
        assertThat(adapter.adapterId()).isEqualTo("mtls");
        assertThat(adapter.order()).isEqualTo(MtlsIdentityAdapter.ORDER).isEqualTo(50);
    }

    @Test
    void rejectsRequestsWithoutAClientCertificate() {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_CN, "(?<principal>.+)", "acme-bank", Jurisdiction.UK)));

        assertThatThrownBy(() -> adapter.authenticate(
                new RequestContext("https", Map.of(), Optional.empty(), Map.of())))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("client certificate");
    }

    @Test
    void rejectsWhenNoRuleMatches() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SAN_URI, "spiffe://.*", "acme-bank", Jurisdiction.UK)), CLOCK);

        assertThatThrownBy(() -> adapter.authenticate(withCertificate(cert("san-dns-worker.pem"))))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("No mTLS mapping rule matched");
    }

    @Test
    void rejectsAnExpiredCertificate() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_CN, "(?<principal>.+)", "acme-bank", Jurisdiction.UK)),
                Clock.fixed(Instant.parse("2040-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThatThrownBy(() -> adapter.authenticate(withCertificate(cert("cn-reporting.pem"))))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void rejectsARuleWithoutPrincipalGroup() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_CN, "svc-[a-z]+", "acme-bank", Jurisdiction.UK)), CLOCK);

        assertThatThrownBy(() -> adapter.authenticate(withCertificate(cert("cn-reporting.pem"))))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("principal");
    }

    @Test
    void rejectsARuleThatProducesNoTenant() throws Exception {
        MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
                Rule.of(CertificateField.SUBJECT_CN, "(?<principal>.+)", null, Jurisdiction.UK)), CLOCK);

        assertThatThrownBy(() -> adapter.authenticate(withCertificate(cert("cn-reporting.pem"))))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("tenant");
    }

    @Test
    void requiresAtLeastOneRule() {
        assertThatThrownBy(() -> new MtlsIdentityAdapter(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
