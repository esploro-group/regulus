package group.esploro.regulus.observability.audit.integrity;

import group.esploro.regulus.observability.audit.AuditEvent;

import java.util.Objects;
import java.util.Optional;

/**
 * An {@link AuditEvent} wrapped with the chain artefacts that make it
 * tamper-evident: the chain it belongs to, the SHA-256 hash of the canonical
 * JSON of the previous event in that chain, the hash of this event, and
 * (optionally) a detached signature over this event's hash.
 *
 * <p>{@code chainIndex} is the zero-based position of the event in the chain
 * — useful for offline verifiers that want to detect gaps without scanning
 * the whole sink. {@code chainId} names the writer's chain so several replicas
 * can each keep a verifiable chain; events with different chain ids are never
 * interleaved into one chain.
 */
public record SealedAuditEvent(
        AuditEvent event,
        String chainId,
        long chainIndex,
        String previousEventHash,
        String eventHash,
        Optional<String> signature,
        String keyId) {

    /** Chain id used when an event is sealed without naming a chain. */
    public static final String DEFAULT_CHAIN_ID = "default";

    public SealedAuditEvent {
        Objects.requireNonNull(event, "event");
        chainId = chainId == null || chainId.isBlank() ? DEFAULT_CHAIN_ID : chainId;
        Objects.requireNonNull(previousEventHash, "previousEventHash");
        Objects.requireNonNull(eventHash, "eventHash");
        Objects.requireNonNull(signature, "signature");
        Objects.requireNonNull(keyId, "keyId");
    }

    /** Convenience constructor for an event sealed in the {@link #DEFAULT_CHAIN_ID} chain. */
    public SealedAuditEvent(AuditEvent event,
                            long chainIndex,
                            String previousEventHash,
                            String eventHash,
                            Optional<String> signature,
                            String keyId) {
        this(event, DEFAULT_CHAIN_ID, chainIndex, previousEventHash, eventHash, signature, keyId);
    }
}
