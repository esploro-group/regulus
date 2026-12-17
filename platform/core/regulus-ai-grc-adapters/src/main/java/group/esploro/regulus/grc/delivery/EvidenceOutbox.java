package group.esploro.regulus.grc.delivery;

import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.time.Instant;
import java.util.List;

/**
 * Durable queue of evidence waiting to reach a GRC tool.
 *
 * <p>The contract that makes delivery at-least-once: {@link #store} happens before the first
 * attempt, and an entry leaves {@link #pending()} only when the receiver has acknowledged it
 * ({@link #markDelivered}) or the retry cap is exhausted ({@link #markDeadLettered}). An entry
 * must survive a restart of the process, so an implementation that only holds state in memory is
 * not an outbox.
 */
public interface EvidenceOutbox {

    /** Persists the envelope and returns its outbox id. */
    String store(GrcEvidenceEnvelope envelope);

    /** Entries not yet delivered or dead-lettered, oldest first. */
    List<OutboxEntry> pending();

    /**
     * Whether the entry is still waiting for delivery. A drain may hold a {@link #pending()}
     * listing taken before another thread delivered the entry; this check closes that window.
     */
    boolean isPending(String id);

    /** Records a failed attempt and the next time it is due. */
    void reschedule(String id, int attempts, Instant nextAttemptAt);

    /** Removes an entry after the receiver acknowledged it. */
    void markDelivered(String id);

    /** Moves an entry out of the delivery loop with its final attempt count, keeping it for inspection. */
    void markDeadLettered(String id, int attempts, String reason);

    /** Dead-lettered entries, oldest first. */
    List<DeadLetter> deadLetters();
}
