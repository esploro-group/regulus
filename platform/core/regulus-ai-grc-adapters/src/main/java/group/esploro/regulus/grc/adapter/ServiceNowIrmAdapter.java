package group.esploro.regulus.grc.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Base64;
import java.util.Map;

/**
 * Posts evidence into ServiceNow IRM's control-evidence table.
 *
 * <p>Default endpoint: {@code /api/now/table/sn_grc_control_evidence}.
 * Authentication: basic (username + password) or OAuth2 access token.
 *
 * <p><strong>Experimental.</strong> The endpoint, the row shape and the column names have not been
 * verified against a live ServiceNow instance or the published Table API reference; the defaults
 * are the columns the IRM control-evidence table is documented to carry. Adopters with extended
 * schemas should pass a custom {@code fieldMappings} map. See
 * {@code documentation/docs/governance/grc/servicenow-irm.md}.
 */
public final class ServiceNowIrmAdapter implements GrcEvidenceAdapter {

    public static final Map<String, String> DEFAULT_FIELD_MAPPINGS = Map.ofEntries(
            Map.entry("eventId", "u_external_id"),
            Map.entry("occurredAt", "u_collected_at"),
            Map.entry("controlFrameworkId", "u_framework"),
            Map.entry("controlId", "u_control"),
            Map.entry("kind", "u_evidence_type"),
            Map.entry("actor", "u_collected_by"),
            Map.entry("result", "u_state"),
            Map.entry("auditEventLink", "u_source_link")
    );

    private static final String VENDOR = "ServiceNow IRM";
    private static final String EVIDENCE_PATH = "/api/now/table/sn_grc_control_evidence";

    private final URI baseUri;
    private final String authHeader;
    private final Map<String, String> fieldMappings;
    private final VendorHttp http = new VendorHttp();
    private final ObjectMapper mapper = AdapterJson.mapper();

    public ServiceNowIrmAdapter(URI baseUri, String username, String password,
                                Map<String, String> fieldMappings) {
        this.baseUri = baseUri;
        this.authHeader = "Basic " + Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes());
        this.fieldMappings = fieldMappings != null ? fieldMappings : DEFAULT_FIELD_MAPPINGS;
    }

    /** OAuth2 bearer-token constructor. */
    public ServiceNowIrmAdapter(URI baseUri, String bearerToken,
                                Map<String, String> fieldMappings) {
        this.baseUri = baseUri;
        this.authHeader = "Bearer " + bearerToken;
        this.fieldMappings = fieldMappings != null ? fieldMappings : DEFAULT_FIELD_MAPPINGS;
    }

    @Override public String vendorId() { return "servicenow-irm"; }

    @Override
    public void emit(GrcEvidenceEnvelope envelope) {
        byte[] body = AdapterJson.toJson(mapper, EvidenceRow.of(envelope, fieldMappings));
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve(EVIDENCE_PATH))
                .header("Authorization", authHeader)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        http.post(VENDOR, request, envelope.eventId());
    }
}
