package group.esploro.regulus.observability.audit.integrity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.identity.crypto.Ed25519;
import group.esploro.regulus.identity.crypto.KeyProvider;
import group.esploro.regulus.identity.crypto.SigningKey;
import group.esploro.regulus.identity.crypto.VerificationKey;
import group.esploro.regulus.observability.audit.AuditEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Default {@link AuditChain}. SHA-256 over a canonical JSON representation
 * of each event; when a {@link KeyProvider} is supplied, each {@link #append}
 * also signs the event hash with the provider's default Ed25519 signing key
 * and records the base64 signature and key id in the {@link SealedAuditEvent}.
 * Canonicalisation uses Jackson with keys sorted alphabetically so two
 * semantically equal events produce identical hashes regardless of map
 * ordering.
 *
 * <p>{@link #verify} checks the hash chain first, then the signature when a
 * provider is configured: every sealed event must carry a signature that
 * verifies under the key named by its {@code keyId}. A chain verified without
 * a provider must not carry signatures (fail closed), so a signed chain cannot
 * be silently downgraded by dropping the key material.
 */
public final class HashChainAuditChain implements AuditChain {

    public static final String GENESIS_HASH = "0".repeat(64);

    private final ObjectMapper canonicalMapper;
    private final Optional<KeyProvider> keyProvider;
    private final String keyId;
    private final AtomicReference<String> previousHash = new AtomicReference<>(GENESIS_HASH);
    private final AtomicLong nextIndex = new AtomicLong(0L);

    public HashChainAuditChain() {
        this(null);
    }

    public HashChainAuditChain(KeyProvider keyProvider) {
        this.canonicalMapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .build();
        this.keyProvider = Optional.ofNullable(keyProvider);
        this.keyId = keyProvider == null ? "" : keyProvider.defaultSigningKeyId();
    }

    @Override
    public synchronized SealedAuditEvent append(AuditEvent event) {
        String prev = previousHash.get();
        String hash = hash(prev, event);
        long index = nextIndex.getAndIncrement();
        previousHash.set(hash);
        return new SealedAuditEvent(event, index, prev, hash, sign(hash), keyId);
    }

    @Override
    public boolean verify(List<SealedAuditEvent> chain) {
        if (chain == null || chain.isEmpty()) {
            return true;
        }
        String prev = GENESIS_HASH;
        long expectedIndex = 0L;
        for (SealedAuditEvent sealed : chain) {
            if (sealed.chainIndex() != expectedIndex) {
                return false;
            }
            if (!sealed.previousEventHash().equals(prev)) {
                return false;
            }
            String recomputed = hash(prev, sealed.event());
            if (!recomputed.equals(sealed.eventHash())) {
                return false;
            }
            if (!signatureValid(sealed)) {
                return false;
            }
            prev = sealed.eventHash();
            expectedIndex++;
        }
        return true;
    }

    private Optional<String> sign(String eventHash) {
        return keyProvider.map(provider -> {
            SigningKey signingKey = provider.signingKey(keyId);
            if (signingKey == null) {
                throw new IllegalStateException("KeyProvider has no signing key for '" + keyId + "'");
            }
            byte[] signature = Ed25519.sign(signingKey, eventHash.getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(signature);
        });
    }

    private boolean signatureValid(SealedAuditEvent sealed) {
        if (keyProvider.isEmpty()) {
            return sealed.signature().isEmpty();
        }
        if (sealed.signature().isEmpty()) {
            return false;
        }
        VerificationKey verificationKey = keyProvider.get().verificationKey(sealed.keyId());
        if (verificationKey == null) {
            return false;
        }
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(sealed.signature().get());
        } catch (IllegalArgumentException e) {
            return false;
        }
        return Ed25519.verify(
                verificationKey, sealed.eventHash().getBytes(StandardCharsets.US_ASCII), signature);
    }

    private String hash(String previousHash, AuditEvent event) {
        try {
            byte[] canonical = canonicalMapper.writeValueAsBytes(event);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(previousHash.getBytes(StandardCharsets.US_ASCII));
            md.update((byte) '|');
            md.update(canonical);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to canonicalise audit event", e);
        }
    }
}
