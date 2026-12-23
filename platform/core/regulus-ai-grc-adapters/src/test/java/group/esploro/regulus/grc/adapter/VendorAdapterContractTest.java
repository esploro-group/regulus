package group.esploro.regulus.grc.adapter;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * WireMock contract tests for the four HTTP adapters: each one posts the mapped row to its vendor
 * path with its auth header, accepts a 2xx, and turns 400/401, 429 and 5xx into the matching
 * retry verdict, honouring {@code Retry-After}.
 *
 * <p>The vendor-side assertions are from the adapters' documented request shapes; they are not a
 * live-vendor verification (the adapters are marked experimental until someone checks them
 * against a real tenant).
 */
class VendorAdapterContractTest {

    private WireMockServer server;

    @BeforeEach
    void startWireMock() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
    }

    @AfterEach
    void stopWireMock() {
        server.stop();
    }

    /** One adapter factory per vendor, so the same contract tests run against all four. */
    enum Vendor {
        SERVICENOW("/api/now/table/sn_grc_control_evidence") {
            @Override
            GrcEvidenceAdapter adapter(String baseUrl) {
                return new ServiceNowIrmAdapter(URI.create(baseUrl), "svc-user", "svc-pass", null);
            }

            @Override
            void verifyAuth(RequestPatternBuilder request) {
                request.withHeader("Authorization", equalTo("Basic c3ZjLXVzZXI6c3ZjLXBhc3M="));
            }

            @Override
            String expectedRowJson() {
                return """
                        {"u_external_id":"01J6X4ABCDEFG","u_collected_at":"2026-05-14T11:23:09.123Z",
                         "u_framework":"iso-42001","u_control":"A.7.3","u_evidence_type":"CONTROL_TEST",
                         "u_collected_by":"user:1","u_state":"pass","u_source_link":"regulus-audit://01J6X4ABCDEFG"}""";
            }
        },
        ONETRUST("/api/aigov/v1/evidence") {
            @Override
            GrcEvidenceAdapter adapter(String baseUrl) {
                return new OneTrustAiGovernanceAdapter(URI.create(baseUrl), "ot-api-key", null);
            }

            @Override
            void verifyAuth(RequestPatternBuilder request) {
                request.withHeader("X-OneTrust-API-Key", equalTo("ot-api-key"));
            }

            @Override
            String expectedRowJson() {
                return """
                        {"externalId":"01J6X4ABCDEFG","collectedAt":"2026-05-14T11:23:09.123Z",
                         "framework":"iso-42001","controlReference":"A.7.3","evidenceType":"CONTROL_TEST",
                         "collectedBy":"user:1","outcome":"pass","sourceUri":"regulus-audit://01J6X4ABCDEFG"}""";
            }
        },
        METRICSTREAM("/api/v1/intake/regulus-app/evidence") {
            @Override
            GrcEvidenceAdapter adapter(String baseUrl) {
                return new MetricStreamAdapter(URI.create(baseUrl), "ms-token", "regulus-app", null);
            }

            @Override
            void verifyAuth(RequestPatternBuilder request) {
                request.withHeader("Authorization", equalTo("Bearer ms-token"));
            }

            @Override
            String expectedRowJson() {
                return """
                        {"EvidenceID":"01J6X4ABCDEFG","CollectedDate":"2026-05-14T11:23:09.123Z",
                         "Framework":"iso-42001","ControlID":"A.7.3","EvidenceType":"CONTROL_TEST",
                         "CollectedBy":"user:1","Status":"pass","SourceURL":"regulus-audit://01J6X4ABCDEFG"}""";
            }
        },
        WEBHOOK("/hook") {
            @Override
            GrcEvidenceAdapter adapter(String baseUrl) {
                return new WebhookAdapter(URI.create(baseUrl + path),
                        HexFormat.of().parseHex("deadbeef".repeat(8)));
            }

            @Override
            void verifyAuth(RequestPatternBuilder request) {
                request.withHeader("X-Regulus-Signature", WireMock.matching("sha256=[0-9a-f]{64}"));
            }

            @Override
            String expectedRowJson() {
                return """
                        {"eventId":"01J6X4ABCDEFG","occurredAt":"2026-05-14T11:23:09.123Z",
                         "controlFrameworkId":"iso-42001","controlId":"A.7.3","complianceProfileId":"uk-gdpr",
                         "regulationClause":"Art. 25","kind":"CONTROL_TEST","actor":"user:1","result":"pass",
                         "attributes":{"mechanism":"pii-redaction"},
                         "auditEventLink":"regulus-audit://01J6X4ABCDEFG"}""";
            }
        };

        final String path;

        Vendor(String path) {
            this.path = path;
        }

        abstract GrcEvidenceAdapter adapter(String baseUrl);

        abstract void verifyAuth(RequestPatternBuilder request);

        abstract String expectedRowJson();
    }

    private static GrcEvidenceEnvelope envelope() {
        return new GrcEvidenceEnvelope(
                "01J6X4ABCDEFG", Instant.parse("2026-05-14T11:23:09.123Z"),
                "iso-42001", "A.7.3", "uk-gdpr", "Art. 25",
                EvidenceKind.CONTROL_TEST, "user:1", "pass",
                Map.of("mechanism", "pii-redaction"),
                URI.create("regulus-audit://01J6X4ABCDEFG"));
    }


    @ParameterizedTest
    @EnumSource(Vendor.class)
    void postsTheMappedRowToTheVendorPathAndAccepts2xx(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).willReturn(aResponse().withStatus(202)));

        vendor.adapter(server.baseUrl()).emit(envelope());

        RequestPatternBuilder request = postRequestedFor(urlEqualTo(vendor.path))
                .withHeader("Content-Type", equalTo("application/json"))
                .withHeader("Idempotency-Key", equalTo("01J6X4ABCDEFG"))
                .withRequestBody(equalToJson(vendor.expectedRowJson(), true, true));
        vendor.verifyAuth(request);
        server.verify(request);
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aRedeliveryCarriesTheSameIdempotencyKey(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).inScenario("rate-limited")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(429))
                .willSetStateTo("accepted"));
        server.stubFor(post(urlEqualTo(vendor.path)).inScenario("rate-limited")
                .whenScenarioStateIs("accepted")
                .willReturn(aResponse().withStatus(202)));
        GrcEvidenceAdapter adapter = vendor.adapter(server.baseUrl());

        assertThatThrownBy(() -> adapter.emit(envelope())).isInstanceOf(GrcDeliveryException.class);
        adapter.emit(envelope());

        server.verify(2, postRequestedFor(urlEqualTo(vendor.path))
                .withHeader("Idempotency-Key", equalTo("01J6X4ABCDEFG")));
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aServerErrorIsRetryable(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> vendor.adapter(server.baseUrl()).emit(envelope()))
                .isInstanceOfSatisfying(GrcDeliveryException.class, failure -> {
                    assertThat(failure.getStatusCode()).isEqualTo(503);
                    assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.RETRYABLE);
                    assertThat(failure.getRetryAfter()).isNull();
                });
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void a429CarriesTheRetryAfterHint(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).willReturn(aResponse()
                .withStatus(429)
                .withHeader("Retry-After", "120")
                .withBody("slow down")));

        assertThatThrownBy(() -> vendor.adapter(server.baseUrl()).emit(envelope()))
                .isInstanceOfSatisfying(GrcDeliveryException.class, failure -> {
                    assertThat(failure.getStatusCode()).isEqualTo(429);
                    assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.RETRYABLE);
                    assertThat(failure.getRetryAfter()).isEqualTo(Duration.ofSeconds(120));
                    assertThat(failure.getMessage()).contains("slow down");
                });
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void anAuthFailureIsPermanentAndCarriesTheBodySummary(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).willReturn(aResponse()
                .withStatus(401)
                .withBody("{\"error\":\"invalid credentials\"}")));

        assertThatThrownBy(() -> vendor.adapter(server.baseUrl()).emit(envelope()))
                .isInstanceOfSatisfying(GrcDeliveryException.class, failure -> {
                    assertThat(failure.getStatusCode()).isEqualTo(401);
                    assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.PERMANENT);
                    assertThat(failure.getMessage()).contains("401").contains("invalid credentials");
                });
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aBadRequestIsPermanent(Vendor vendor) {
        server.stubFor(post(urlEqualTo(vendor.path)).willReturn(aResponse().withStatus(400)));

        assertThatThrownBy(() -> vendor.adapter(server.baseUrl()).emit(envelope()))
                .isInstanceOfSatisfying(GrcDeliveryException.class,
                        failure -> assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.PERMANENT));
    }

    @ParameterizedTest
    @EnumSource(Vendor.class)
    void aConnectionFailureIsATransportFailure(Vendor vendor) {
        String baseUrl = server.baseUrl();
        server.stop();

        assertThatThrownBy(() -> vendor.adapter(baseUrl).emit(envelope()))
                .isInstanceOfSatisfying(GrcDeliveryException.class, failure -> {
                    assertThat(failure.getStatusCode()).isZero();
                    assertThat(failure.verdict()).isEqualTo(GrcDeliveryException.Verdict.RETRYABLE);
                });
    }

    @Nested
    @DisplayName("ServiceNow bearer token")
    class ServiceNowBearer {

        @Test
        void sendsTheBearerTokenInsteadOfBasicAuth() {
            server.stubFor(post(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                    .willReturn(aResponse().withStatus(200)));
            GrcEvidenceAdapter adapter = new ServiceNowIrmAdapter(
                    URI.create(server.baseUrl()), "ya29.token", null);

            adapter.emit(envelope());

            server.verify(postRequestedFor(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                    .withHeader("Authorization", equalTo("Bearer ya29.token")));
        }
    }

    @Test
    void aCustomFieldMappingRenamesOnlyTheMappedColumns() {
        server.stubFor(post(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .willReturn(aResponse().withStatus(201)));
        GrcEvidenceAdapter adapter = new ServiceNowIrmAdapter(
                URI.create(server.baseUrl()), "tok",
                Map.of("eventId", "ext_id_custom", "occurredAt", "collected_at_custom"));

        adapter.emit(envelope());

        server.verify(postRequestedFor(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .withRequestBody(equalToJson(
                        "{\"ext_id_custom\":\"01J6X4ABCDEFG\",\"collected_at_custom\":\"2026-05-14T11:23:09.123Z\"}",
                        true, true)));
    }

    @Test
    void aCustomFieldMappingCanIncludeComplianceProfileIdAndRegulationClause() {
        server.stubFor(post(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .willReturn(aResponse().withStatus(201)));
        GrcEvidenceAdapter adapter = new ServiceNowIrmAdapter(
                URI.create(server.baseUrl()), "tok",
                Map.of("eventId", "u_external_id", "complianceProfileId", "u_profile",
                        "regulationClause", "u_regulation"));

        adapter.emit(envelope());

        server.verify(postRequestedFor(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .withRequestBody(equalToJson(
                        "{\"u_external_id\":\"01J6X4ABCDEFG\",\"u_profile\":\"uk-gdpr\","
                        + "\"u_regulation\":\"Art. 25\"}", true, true)));
    }

    @Test
    void anEnvelopeWithoutAuditEventLinkLeavesTheSourceColumnOut() {
        server.stubFor(post(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .willReturn(aResponse().withStatus(201)));
        GrcEvidenceAdapter adapter = new ServiceNowIrmAdapter(
                URI.create(server.baseUrl()), "tok", null);
        GrcEvidenceEnvelope withoutLink = new GrcEvidenceEnvelope(
                "01J6X4ABCDEFG", Instant.parse("2026-05-14T11:23:09.123Z"),
                "iso-42001", "A.7.3", "uk-gdpr", "Art. 25",
                EvidenceKind.CONTROL_TEST, "user:1", "pass", Map.of(), null);

        adapter.emit(withoutLink);

        server.verify(postRequestedFor(urlEqualTo("/api/now/table/sn_grc_control_evidence"))
                .withRequestBody(WireMock.notMatching(".*u_source_link.*")));
    }
}
