package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * Where audit events go. Implementations must be safe to call concurrently
 * and must not lose events on transient failure (buffer + retry on the
 * implementation side; or fail-loud if the audit guarantee can't be met).
 */
public interface AuditSink {

    void emit(Map<String, Object> event);

    /**
     * Receives an event already sealed onto the hash chain by an {@link AuditTrail}. The default
     * flattens it with {@link AuditTrail#toMap} (including {@code chain_index},
     * {@code prev_event_hash} and {@code event_hash}) and calls {@link #emit(Map)}.
     */
    default void emitSealed(SealedAuditEvent sealed) {
        emit(AuditTrail.toMap(sealed));
    }

        /**
     * The last event this sink had already written when it was opened, if it persists events and
     * found some. {@link AuditTrail#AuditTrail(AuditSink)} continues the chain from it, so a
     * restart does not start a second chain at the genesis hash. Empty by default.
     */
    default Optional<SealedAuditEvent> lastSealed() {
        return Optional.empty();
    }

    static AuditSink kafka(String topic) {
        return new KafkaAuditSink(topic);
    }

    static AuditSink stdout() {
        return event -> System.out.println("[regulus-audit] " + event);
    }

    /** Appends sealed events to {@code file} as JSON lines that {@code regulus audit verify} checks. */
    static AuditSink jsonl(Path file) {
        return new JsonlAuditSink(file);
    }
}
