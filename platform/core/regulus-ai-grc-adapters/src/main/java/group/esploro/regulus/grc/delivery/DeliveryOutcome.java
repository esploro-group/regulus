package group.esploro.regulus.grc.delivery;

import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.time.Instant;

/**
 * What one delivery attempt did. Sealed so a caller's handling is checked exhaustively by the
 * compiler: delivered, scheduled for a later attempt, or dead-lettered.
 */
public sealed interface DeliveryOutcome permits DeliveryOutcome.Delivered,
        DeliveryOutcome.RetryScheduled, DeliveryOutcome.DeadLettered {

    /** Outbox id of the entry this outcome belongs to. */
    String outboxId();

    /** The receiver acknowledged the evidence and the outbox entry is gone. */
    record Delivered(String outboxId) implements DeliveryOutcome {
    }

    /** A transient failure was recorded; the entry stays in the outbox until {@code nextAttemptAt}. */
    record RetryScheduled(String outboxId, int attempts, Instant nextAttemptAt) implements DeliveryOutcome {
    }

    /** The failure is permanent or the retry cap is reached; the entry left the delivery loop. */
    record DeadLettered(String outboxId, int attempts, String reason, GrcDeliveryException failure)
            implements DeliveryOutcome {
    }

    /** Stores the envelope before any attempt, as the at-least-once contract requires. */
    static String store(EvidenceOutbox outbox, GrcEvidenceEnvelope envelope) {
        return outbox.store(envelope);
    }
}
