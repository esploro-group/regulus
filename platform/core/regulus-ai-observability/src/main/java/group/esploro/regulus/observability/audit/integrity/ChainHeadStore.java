package group.esploro.regulus.observability.audit.integrity;

import java.util.Optional;

/**
 * Reads the last durable position of a hash chain so a restarted
 * {@link HashChainAuditChain} can continue the existing chain instead of
 * starting a new one at index 0. Implementations read from the store that
 * persists the chain, for example the {@code audit_events} table written by
 * {@code DatabaseAuditSink}.
 */
@FunctionalInterface
public interface ChainHeadStore {

    /** The last stored position of {@code chainId}, or empty when the chain has no stored events. */
    Optional<ChainHead> findHead(String chainId);
}
