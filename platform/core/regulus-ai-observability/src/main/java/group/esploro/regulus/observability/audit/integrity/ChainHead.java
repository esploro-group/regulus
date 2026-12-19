package group.esploro.regulus.observability.audit.integrity;

import java.util.Objects;

/**
 * Last durable position of a hash chain, used to resume appending the chain
 * after a writer restarts.
 *
 * @param chainIndex index of the last stored event in the chain
 * @param eventHash  {@code eventHash} of that event
 */
public record ChainHead(long chainIndex, String eventHash) {

    public ChainHead {
        if (chainIndex < 0) {
            throw new IllegalArgumentException("chainIndex must not be negative");
        }
        Objects.requireNonNull(eventHash, "eventHash");
        if (eventHash.isBlank()) {
            throw new IllegalArgumentException("eventHash must not be blank");
        }
    }

    /** Index the next appended event in the chain will receive. */
    public long nextIndex() {
        return Math.addExact(chainIndex, 1L);
    }
}
