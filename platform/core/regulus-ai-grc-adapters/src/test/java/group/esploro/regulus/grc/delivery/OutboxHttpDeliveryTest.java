package group.esploro.regulus.grc.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import group.esploro.regulus.grc.adapter.WebhookAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The outbox with a real HTTP receiver: the receiver is down, evidence is emitted, the receiver
 * comes back and the process "restarts" (a new outbox and delivery over the same directory).
 * Every event must arrive exactly once.
 */
class OutboxHttpDeliveryTest {

    private static final Instant START = Instant.parse("2026-12-18T10:00:00Z");
    private static final String HOOK_PATH = "/hook";
    private static final byte[] HMAC_KEY = HexFormat.of().parseHex("deadbeef".repeat(8));
    private static final RetryPolicy POLICY = new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofSeconds(30), 2.0);

    @TempDir
    Path outboxDir;

    private final MutableClock clock = new MutableClock(START);
    private final ObjectMapper mapper = new ObjectMapper();

    private int port;
    private WireMockServer receiver;

    @BeforeEach
    void reserveAPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        receiver = new WireMockServer(options().port(port));
    }

    @AfterEach
    void stopReceiver() {
        receiver.stop();
    }

    private ReliableEvidenceDelivery delivery() {
        return new ReliableEvidenceDelivery(
                new WebhookAdapter(URI.create("http://127.0.0.1:" + port + HOOK_PATH), HMAC_KEY),
                new FileEvidenceOutbox(outboxDir, clock), POLICY, clock, null);
    }

    @Test
    void receiverOutageThenRecoveryDeliversEveryEventOnceAcrossARestart() throws Exception {
        // the receiver is down: nothing listens on the port yet
        ReliableEvidenceDelivery delivery = delivery();
        delivery.emit(envelope("EV-1"));
        delivery.emit(envelope("EV-2"));
        delivery.emit(envelope("EV-3"));

        assertThat(pending()).hasSize(3);
        assertThat(new FileEvidenceOutbox(outboxDir, clock).deadLetters()).isEmpty();

        // the receiver comes back up after the backoff window
        clock.advance(Duration.ofSeconds(60));
        receiver.start();
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(200)));

        // the process restarts: a brand new outbox and delivery over the same directory
        ReliableEvidenceDelivery restarted = delivery();
        restarted.drain();
        // a second drain must not re-deliver acknowledged events
        restarted.drain();

        assertThat(deliveredEventIds()).containsExactlyInAnyOrder("EV-1", "EV-2", "EV-3");
        assertThat(pending()).isEmpty();
    }

    @Test
    void aPermanentRejectionDeadLettersTheEventAndLeavesTheOthersDeliverable() throws Exception {
        receiver.start();
        // the first event is rejected permanently, the rest are accepted
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(200)));

        ReliableEvidenceDelivery delivery = delivery();
        delivery.emit(envelope("EV-1"));
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(401).withBody("bad signature")));
        assertThatThrownBy(() -> delivery.emit(envelope("EV-2")))
                .isInstanceOf(group.esploro.regulus.grc.GrcDeliveryException.class);
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).willReturn(aResponse().withStatus(200)));
        delivery.emit(envelope("EV-3"));

        assertThat(deliveredEventIds()).containsExactlyInAnyOrder("EV-1", "EV-3");
        assertThat(pending()).isEmpty();
        assertThat(new FileEvidenceOutbox(outboxDir, clock).deadLetters())
                .singleElement()
                .satisfies(letter -> {
                    assertThat(letter.entry().envelope().eventId()).isEqualTo("EV-2");
                    assertThat(letter.reason()).contains("401").contains("bad signature");
                });
    }

    @Test
    void aTransientServerErrorIsRetriedByTheBackgroundDrain() throws Exception {
        receiver.start();
        // first attempt fails with 503, later attempts succeed
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).inScenario("flaky")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("recovered"));
        receiver.stubFor(post(urlEqualTo(HOOK_PATH)).inScenario("flaky")
                .whenScenarioStateIs("recovered")
                .willReturn(aResponse().withStatus(200)));

        RetryPolicy fast = new RetryPolicy(5, Duration.ofMillis(20), Duration.ofMillis(100), 2.0);
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                new WebhookAdapter(URI.create("http://127.0.0.1:" + port + HOOK_PATH), HMAC_KEY),
                new FileEvidenceOutbox(outboxDir), fast, java.time.Clock.systemUTC(), null);
        delivery.start(Duration.ofMillis(25));
        try {
            delivery.emit(envelope("EV-1"));
            awaitDelivered("EV-1", Duration.ofSeconds(5));
            awaitPendingEmpty(Duration.ofSeconds(2));
        } finally {
            delivery.close();
        }

        assertThat(deliveredEventIds()).containsExactly("EV-1");
        assertThat(new FileEvidenceOutbox(outboxDir).pending()).isEmpty();
    }

    private void awaitDelivered(String eventId, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (deliveredEventIds().contains(eventId)) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Event " + eventId + " was not delivered within " + timeout);
    }

    private void awaitPendingEmpty(Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (new FileEvidenceOutbox(outboxDir).pending().isEmpty()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Outbox was not drained within " + timeout);
    }

    private List<OutboxEntry> pending() {
        return new FileEvidenceOutbox(outboxDir, clock).pending();
    }

    /** Event ids of the requests the receiver answered with a 2xx. */
    private List<String> deliveredEventIds() {
        return receiver.getAllServeEvents().stream()
                .filter(serve -> serve.getResponse().getStatus() / 100 == 2)
                .map(serve -> {
                    try {
                        return mapper.readTree(serve.getRequest().getBodyAsString()).get("eventId").asText();
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .toList();
    }

    private static GrcEvidenceEnvelope envelope(String eventId) {
        return new GrcEvidenceEnvelope(
                eventId, Instant.parse("2026-12-18T09:59:00Z"),
                "iso-42001", "A.7.3", "uk-gdpr", "Art. 25",
                EvidenceKind.CONTROL_TEST, "user:1", "pass",
                Map.of("mechanism", "pii-redaction"),
                URI.create("regulus-audit://" + eventId));
    }
}
