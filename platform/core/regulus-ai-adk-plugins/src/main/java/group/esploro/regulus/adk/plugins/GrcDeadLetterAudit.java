package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.grc.delivery.DeadLetter;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Turns a dead-lettered GRC evidence entry into an audit event ({@value #ACTION}) on the plugin's
 * {@link AuditSink}, so a gap in vendor evidence is itself recorded in the audit trail rather
 * than only sitting in the outbox directory.
 *
 * <p>Every value in the event is short and credential-free: the vendor id, the evidence event id,
 * the control it was bound to, the attempt count and the delivery failure summary.
 */
public final class GrcDeadLetterAudit implements Consumer<DeadLetter> {

    public static final String ACTION = "grc-evidence-dead-lettered";

    private final String vendorId;
    private final AuditSink auditSink;

    public GrcDeadLetterAudit(String vendorId, AuditSink auditSink) {
        this.vendorId = vendorId;
        this.auditSink = auditSink;
    }

    @Override
    public void accept(DeadLetter deadLetter) {
        auditSink.emit(toEvent(vendorId, deadLetter));
    }

    /** The audit event for {@code deadLetter}; public so tests and custom handlers can reuse it. */
    public static Map<String, Object> toEvent(String vendorId, DeadLetter deadLetter) {
        var entry = deadLetter.entry();
        var envelope = entry.envelope();
        return Map.of(
                "event_id", UUID.randomUUID().toString(),
                "occurred_at", Instant.now().toString(),
                "action", ACTION,
                "vendor", vendorId,
                "evidence_event_id", Optional.ofNullable(envelope.eventId()).orElse(""),
                "control_framework_id", Optional.ofNullable(envelope.controlFrameworkId()).orElse(""),
                "framework_control_id", Optional.ofNullable(envelope.controlId()).orElse(""),
                "attempts", entry.attempts(),
                "reason", Optional.ofNullable(deadLetter.reason()).orElse(""));
    }
}
