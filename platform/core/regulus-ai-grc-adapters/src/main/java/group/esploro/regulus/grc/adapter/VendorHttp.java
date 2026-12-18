package group.esploro.regulus.grc.adapter;

import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import lombok.extern.slf4j.Slf4j;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * The HTTP exchange shared by the vendor adapters.
 *
 * <p>Every adapter has the same wire contract — POST a JSON body, accept any 2xx, map everything
 * else to a typed {@link GrcDeliveryException} — so the status handling and the failure logging
 * live here once instead of in each adapter. Each request carries the envelope's {@code eventId}
 * as an {@code Idempotency-Key} header, so a receiver that supports idempotency keys collapses a
 * re-delivery on its own. Response bodies are logged only at debug level, because a gateway can
 * echo request headers back in an error body.
 */
@Slf4j
final class VendorHttp {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final HttpClient client;

    VendorHttp() {
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /**
     * Sends {@code request} with the {@code Idempotency-Key} header and returns the response body
     * for a 2xx, or throws a {@link GrcDeliveryException} carrying the status,
     * {@code Retry-After} and a short body summary. A connection failure is reported as a
     * transport failure with status {@code 0}.
     */
    String post(String vendor, HttpRequest request, String idempotencyKey) {
        HttpRequest keyed = HttpRequest.newBuilder(request, (name, value) -> true)
                .header(IDEMPOTENCY_KEY, idempotencyKey)
                .build();
        try {
            HttpResponse<String> response = client.send(keyed, HttpResponse.BodyHandlers.ofString());
            return switch (response.statusCode() / 100) {
                case 2 -> response.body();
                default -> throw rejection(vendor, response);
            };
        } catch (GrcDeliveryException rejected) {
            throw rejected;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw transportFailure(vendor, interrupted);
        } catch (Exception failure) {
            throw transportFailure(vendor, failure);
        }
    }

    /** Sends a HEAD probe; the default health check treats any status below 500 as reachable. */
    HttpRequest headRequest(java.net.URI uri) {
        return HttpRequest.newBuilder(uri).method("HEAD", HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(3))
                .build();
    }

    int headStatus(String vendor, java.net.URI uri) {
        try {
            return client.send(headRequest(uri), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(vendor + " health check interrupted: " + uri, interrupted);
        } catch (Exception failure) {
            throw new IllegalStateException(vendor + " health check failed for " + uri, failure);
        }
    }

    private static GrcDeliveryException rejection(String vendor, HttpResponse<String> response) {
        GrcDeliveryException failure = GrcDeliveryException.fromResponse(vendor, response.statusCode(),
                response.headers().firstValue("Retry-After").orElse(null), response.body());
        log.warn("{} rejected evidence: status={} verdict={}", vendor, failure.getStatusCode(), failure.verdict());
        log.debug("{} rejection body: {}", vendor, response.body());
        return failure;
    }

    private static GrcDeliveryException transportFailure(String vendor, Exception cause) {
        GrcDeliveryException failure = GrcDeliveryException.transportFailure(vendor, cause);
        log.warn("{} delivery failed: {}", vendor, failure.getMessage());
        return failure;
    }
}
