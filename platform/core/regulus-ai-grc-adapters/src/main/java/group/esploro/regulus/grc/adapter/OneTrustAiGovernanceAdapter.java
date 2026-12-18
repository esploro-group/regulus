package group.esploro.regulus.grc.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Map;

/**
 * Posts evidence into OneTrust AI Governance.
 *
 * <p>Default endpoint: {@code /api/aigov/v1/evidence}. Authentication via
 * the {@code X-OneTrust-API-Key} header.
 *
 * <p><strong>Experimental.</strong> The endpoint, the payload shape and the API-key header have
 * not been verified against a live OneTrust tenant or the developer portal; the field names are
 * the documented AI Governance evidence fields. Override them with {@code fieldMappings}. See
 * {@code documentation/docs/governance/grc/onetrust.md}.
 */
public final class OneTrustAiGovernanceAdapter implements GrcEvidenceAdapter {

    public static final Map<String, String> DEFAULT_FIELD_MAPPINGS = Map.ofEntries(
            Map.entry("eventId", "externalId"),
            Map.entry("occurredAt", "collectedAt"),
            Map.entry("controlFrameworkId", "framework"),
            Map.entry("controlId", "controlReference"),
            Map.entry("kind", "evidenceType"),
            Map.entry("actor", "collectedBy"),
            Map.entry("result", "outcome"),
            Map.entry("auditEventLink", "sourceUri")
    );

    private static final String VENDOR = "OneTrust AI Governance";
    private static final String EVIDENCE_PATH = "/api/aigov/v1/evidence";

    private final URI baseUri;
    private final String apiKey;
    private final Map<String, String> fieldMappings;
    private final VendorHttp http = new VendorHttp();
    private final ObjectMapper mapper = AdapterJson.mapper();

    public OneTrustAiGovernanceAdapter(URI baseUri, String apiKey,
                                       Map<String, String> fieldMappings) {
        this.baseUri = baseUri;
        this.apiKey = apiKey;
        this.fieldMappings = fieldMappings != null ? fieldMappings : DEFAULT_FIELD_MAPPINGS;
    }

    @Override public String vendorId() { return "onetrust-ai-gov"; }

    @Override
    public void emit(GrcEvidenceEnvelope envelope) {
        byte[] body = AdapterJson.toJson(mapper, EvidenceRow.of(envelope, fieldMappings));
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve(EVIDENCE_PATH))
                .header("X-OneTrust-API-Key", apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        http.post(VENDOR, request, envelope.eventId());
    }
}
