package group.esploro.regulus.grc.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Map;

/**
 * Posts evidence into MetricStream's intake API.
 *
 * <p>Default endpoint: {@code /api/v1/intake/{app}/evidence} where {@code {app}} is the configured
 * intake application ({@code AIControlEvidence} unless overridden). Authentication: bearer token.
 *
 * <p><strong>Experimental.</strong> The endpoint, the payload shape and the auth header have not
 * been verified against a live MetricStream instance or the integration guide; the field names
 * are the documented intake evidence fields. Override them with {@code fieldMappings}. See
 * {@code documentation/docs/governance/grc/metricstream.md}.
 */
public final class MetricStreamAdapter implements GrcEvidenceAdapter {

    public static final Map<String, String> DEFAULT_FIELD_MAPPINGS = Map.ofEntries(
            Map.entry("eventId", "EvidenceID"),
            Map.entry("occurredAt", "CollectedDate"),
            Map.entry("controlFrameworkId", "Framework"),
            Map.entry("controlId", "ControlID"),
            Map.entry("kind", "EvidenceType"),
            Map.entry("actor", "CollectedBy"),
            Map.entry("result", "Status"),
            Map.entry("auditEventLink", "SourceURL")
    );

    private static final String VENDOR = "MetricStream";

    private final URI baseUri;
    private final String authToken;
    private final String intakeAppName;
    private final Map<String, String> fieldMappings;
    private final VendorHttp http = new VendorHttp();
    private final ObjectMapper mapper = AdapterJson.mapper();

    public MetricStreamAdapter(URI baseUri, String authToken, String intakeAppName,
                               Map<String, String> fieldMappings) {
        this.baseUri = baseUri;
        this.authToken = authToken;
        this.intakeAppName = intakeAppName;
        this.fieldMappings = fieldMappings != null ? fieldMappings : DEFAULT_FIELD_MAPPINGS;
    }

    @Override public String vendorId() { return "metricstream"; }

    @Override
    public void emit(GrcEvidenceEnvelope envelope) {
        byte[] body = AdapterJson.toJson(mapper, EvidenceRow.of(envelope, fieldMappings));
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve("/api/v1/intake/" + intakeAppName + "/evidence"))
                .header("Authorization", "Bearer " + authToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        http.post(VENDOR, request, envelope.eventId());
    }
}
