package group.esploro.regulus.grc.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/**
 * Generic JSON webhook adapter. Posts {@link GrcEvidenceEnvelope}s to an
 * arbitrary endpoint with an HMAC-SHA256 signature in the
 * {@code X-Regulus-Signature} header so the receiver can verify
 * provenance.
 *
 * <p>Use this for: LogicGate, Riskonnect, RSA Archer, IBM OpenPages, or a
 * bespoke internal GRC pipeline.
 */
@Slf4j
public final class WebhookAdapter implements GrcEvidenceAdapter {

    private static final String VENDOR = "Webhook";

    private final URI endpoint;
    private final byte[] hmacKey;
    private final VendorHttp http = new VendorHttp();
    private final ObjectMapper mapper = AdapterJson.mapper();

    public WebhookAdapter(URI endpoint, byte[] hmacKey) {
        this.endpoint = endpoint;
        this.hmacKey = hmacKey.clone();
    }

    @Override public String vendorId() { return "webhook"; }

    @Override
    public void emit(GrcEvidenceEnvelope envelope) {
        byte[] body = AdapterJson.toJson(mapper, envelope);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .header("X-Regulus-Signature", "sha256=" + sign(body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        http.post(VENDOR + " " + endpoint, request, envelope.eventId());
    }

    private String sign(byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable in this JVM", e);
        }
    }

    @Override
    public void healthCheck() {
        // 2xx / 4xx both mean "reachable"; only 5xx or a connection error is unhealthy.
        int status = http.headStatus(VENDOR, endpoint);
        if (status >= 500) {
            log.warn("{} health check returned {}", VENDOR, status);
            throw new IllegalStateException("Webhook health check failed: " + endpoint + " returned " + status);
        }
    }
}
