package group.esploro.regulus.grc.delivery;

import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.time.Instant;

/**
 * One evidence record waiting in the outbox.
 *
 * @param id            outbox id, stable across restarts
 * @param envelope      the evidence to deliver
 * @param attempts      delivery attempts made so far (0 when just stored)
 * @param nextAttemptAt when the next attempt is due; {@code null} means immediately
 */
public record OutboxEntry(String id, GrcEvidenceEnvelope envelope, int attempts, Instant nextAttemptAt) {
}
