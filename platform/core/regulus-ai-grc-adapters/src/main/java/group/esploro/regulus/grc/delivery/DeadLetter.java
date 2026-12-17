package group.esploro.regulus.grc.delivery;

/**
 * An entry the retry layer gave up on, and why.
 *
 * @param entry  the undelivered outbox entry
 * @param reason short human-readable cause, safe for logs and audit events
 */
public record DeadLetter(OutboxEntry entry, String reason) {
}
