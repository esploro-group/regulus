package group.esploro.regulus.observability.audit.integrity;

import group.esploro.regulus.identity.crypto.KeyProvider;
import group.esploro.regulus.observability.audit.AuditEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Default {@link AuditChain}. SHA-256 over a canonical JSON representation
 * of each event; optional detached signature when a {@link KeyProvider} is
 * supplied. Canonicalisation uses Jackson with keys sorted alphabetically
 * so two semantically equal events produce identical hashes regardless of
 * map ordering.
 *
 * <p>A chain is identified by its {@code chainId}. Each writer (process or
 * replica) uses its own chain id, so replicas never contend for the same
 * sequence and each stored chain verifies on its own. A restarted writer that
 * keeps its chain id resumes from the last persisted {@link ChainHead} passed
 * to the constructor; events appended before and after the restart form one
 * contiguous, verifiable chain.
 *
 * <p>Signature implementation is left as a follow-up — the SPI shape is
 * stable and {@code keyId()} is recorded in every sealed event so
 * verifiers know which key to fetch even before the signing milestone
 * lands.
 */
public final class HashChainAuditChain implements AuditChain {

    public static final String GENESIS_HASH = "0".repeat(64);

    /** Why a chain failed verification, for callers that need to report the first problem. */
    public enum FailureReason {
        /** The event's {@code chainIndex} is not the expected next index. */
        INDEX_GAP("index gap"),
        /** The event belongs to a different chain than the first event. */
        CHAIN_ID_MISMATCH("chain-id mismatch"),
        /** The event's {@code previousEventHash} does not match the predecessor's hash. */
        PREVIOUS_HASH_MISMATCH("previous-hash mismatch"),
        /** The recomputed hash of the event does not match its recorded {@code eventHash}. */
        EVENT_HASH_MISMATCH("event-hash mismatch");

        private final String label;

        FailureReason(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** The first event that breaks a hash chain, and why. */
    public record ChainFailure(long chainIndex, FailureReason reason) {
    }

    private final String chainId;
    private final String keyId;
    private final AtomicReference<String> previousHash;
    private final AtomicLong nextIndex;

    public HashChainAuditChain() {
        this(SealedAuditEvent.DEFAULT_CHAIN_ID, null, null);
    }

    public HashChainAuditChain(KeyProvider keyProvider) {
        this(SealedAuditEvent.DEFAULT_CHAIN_ID, null, keyProvider);
    }

    public HashChainAuditChain(String chainId, KeyProvider keyProvider) {
        this(chainId, null, keyProvider);
    }

    /**
     * Creates the chain named {@code chainId}. When {@code head} is not null
     * the chain continues after that persisted position (restart/resume); when
     * it is null the chain starts at index 0 with {@link #GENESIS_HASH}.
     */
    public HashChainAuditChain(String chainId, ChainHead head, KeyProvider keyProvider) {
        this.chainId = requireChainId(chainId);
        this.keyId = keyProvider == null ? "" : keyProvider.defaultSigningKeyId();
        this.previousHash = new AtomicReference<>(head == null ? GENESIS_HASH : head.eventHash());
        this.nextIndex = new AtomicLong(head == null ? 0L : head.nextIndex());
    }

    public String chainId() {
        return chainId;
    }

    @Override
    public synchronized SealedAuditEvent append(AuditEvent event) {
        String prev = previousHash.get();
        String hash = hash(prev, event);
        long index = nextIndex.getAndIncrement();
        previousHash.set(hash);
        return new SealedAuditEvent(event, chainId, index, prev, hash, Optional.empty(), keyId);
    }

    /**
     * Returns the first event that breaks the chain, or {@link Optional#empty()}
     * when the chain is intact. An empty or null chain has no broken event and
     * is reported as verified — callers that must reject an empty chain (such as
     * {@code regulus audit verify}) need to check that separately.
     */
    public Optional<ChainFailure> firstFailure(List<SealedAuditEvent> chain) {
        if (chain == null || chain.isEmpty()) {
            return Optional.empty();
        }
        String chainId = chain.get(0).chainId();
        String prev = GENESIS_HASH;
        long expectedIndex = 0L;
        for (SealedAuditEvent sealed : chain) {
            if (!chainId.equals(sealed.chainId())) {
                return Optional.of(new ChainFailure(sealed.chainIndex(), FailureReason.CHAIN_ID_MISMATCH));
            }
            if (sealed.chainIndex() != expectedIndex) {
                return Optional.of(new ChainFailure(sealed.chainIndex(), FailureReason.INDEX_GAP));
            }
            if (!sealed.previousEventHash().equals(prev)) {
                return Optional.of(new ChainFailure(sealed.chainIndex(), FailureReason.PREVIOUS_HASH_MISMATCH));
            }
            String recomputed = hash(prev, sealed.event());
            if (!recomputed.equals(sealed.eventHash())) {
                return Optional.of(new ChainFailure(sealed.chainIndex(), FailureReason.EVENT_HASH_MISMATCH));
            }
            prev = sealed.eventHash();
            expectedIndex++;
        }
        return Optional.empty();
    }

    @Override
    public boolean verify(List<SealedAuditEvent> chain) {
        return firstFailure(chain).isEmpty();
    }

    private String hash(String previousHash, AuditEvent event) {
        try {
            byte[] canonical = CanonicalAuditJson.bytes(event);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(previousHash.getBytes(StandardCharsets.US_ASCII));
            md.update((byte) '|');
            md.update(canonical);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String requireChainId(String chainId) {
        if (chainId == null || chainId.isBlank()) {
            throw new IllegalArgumentException("chainId must not be blank");
        }
        return chainId;
    }
}
