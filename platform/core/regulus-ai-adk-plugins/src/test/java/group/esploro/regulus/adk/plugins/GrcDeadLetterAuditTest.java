package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import group.esploro.regulus.grc.delivery.DeadLetter;
import group.esploro.regulus.grc.delivery.FileEvidenceOutbox;
import group.esploro.regulus.grc.delivery.OutboxEntry;
import group.esploro.regulus.grc.delivery.ReliableEvidenceDelivery;
import group.esploro.regulus.grc.delivery.RetryPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrcDeadLetterAuditTest {

    private static GrcEvidenceEnvelope envelope() {
        return new GrcEvidenceEnvelope(
                "01J6X4ABCDEFG", Instant.parse("2026-05-14T11:23:09.123Z"),
                "iso-42001", "A.7.3", "uk-gdpr", "Art. 25",
                EvidenceKind.CONTROL_TEST, "user:1", "pass",
                Map.of("mechanism", "pii-redaction"),
                URI.create("regulus-audit://01J6X4ABCDEFG"));
    }

    @Test
    void turnsADeadLetterIntoAnAuditEvent() {
        List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        AuditSink sink = events::add;
        DeadLetter deadLetter = new DeadLetter(
                new OutboxEntry("0000001-id", envelope(), 3, null), "ServiceNow IRM returned 503: maintenance");

        new GrcDeadLetterAudit("servicenow-irm", sink).accept(deadLetter);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event).containsEntry("action", GrcDeadLetterAudit.ACTION);
            assertThat(event).containsEntry("vendor", "servicenow-irm");
            assertThat(event).containsEntry("evidence_event_id", "01J6X4ABCDEFG");
            assertThat(event).containsEntry("control_framework_id", "iso-42001");
            assertThat(event).containsEntry("framework_control_id", "A.7.3");
            assertThat(event).containsEntry("attempts", 3);
            assertThat((String) event.get("reason")).isEqualTo("ServiceNow IRM returned 503: maintenance");
            assertThat(event.keySet()).contains("event_id", "occurred_at");
            assertThat((String) event.get("event_id")).isNotBlank();
            assertThat(Instant.parse((String) event.get("occurred_at"))).isNotNull();
        });
    }

    @Test
    void reliableDeliveryRaisesTheAuditEventWhenAPermanentFailureDeadLetters(@TempDir Path outboxDir) {
        List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        GrcEvidenceAdapter rejecting = new GrcEvidenceAdapter() {
            @Override public String vendorId() { return "onetrust-ai-gov"; }
            @Override public void emit(GrcEvidenceEnvelope envelope) {
                throw GrcDeliveryException.fromResponse("OneTrust AI Governance", 401, null, "invalid API key");
            }
        };
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                rejecting,
                new FileEvidenceOutbox(outboxDir),
                new RetryPolicy(3, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0),
                java.time.Clock.systemUTC(),
                new GrcDeadLetterAudit("onetrust-ai-gov", events::add));

        assertThatThrownBy(() -> delivery.emit(envelope()))
                .isInstanceOf(GrcDeliveryException.class);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event).containsEntry("action", GrcDeadLetterAudit.ACTION);
            assertThat(event).containsEntry("vendor", "onetrust-ai-gov");
            assertThat(event).containsEntry("attempts", 1);
            assertThat((String) event.get("reason")).contains("401").contains("invalid API key");
        });
    }
}
