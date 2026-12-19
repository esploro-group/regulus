package group.esploro.regulus.observability.audit.integrity;

import group.esploro.regulus.identity.crypto.Ed25519;
import group.esploro.regulus.identity.crypto.KeyProvider;
import group.esploro.regulus.identity.crypto.SigningKey;
import group.esploro.regulus.identity.crypto.VerificationKey;
import group.esploro.regulus.observability.audit.AuditEvent;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HashChainAuditChainTest {

    private static AuditEvent event(String message) {
        return AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-" + message)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message(message)
                .build();
    }

    @Test
    void appendBuildsContiguousChain() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            sealed.add(chain.append(event("e" + i)));
        }

        assertThat(sealed).hasSize(5);
        assertThat(sealed.get(0).previousEventHash()).isEqualTo(HashChainAuditChain.GENESIS_HASH);
        for (int i = 0; i < sealed.size(); i++) {
            assertThat(sealed.get(i).chainIndex()).isEqualTo(i);
        }
        for (int i = 1; i < sealed.size(); i++) {
            assertThat(sealed.get(i).previousEventHash())
                    .isEqualTo(sealed.get(i - 1).eventHash());
        }
    }

    @Test
    void verifyAcceptsIntactChain() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c")));

        assertThat(new HashChainAuditChain().verify(sealed)).isTrue();
    }

    @Test
    void verifyRejectsTamperedEvent() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c"))));

        // Mutate the middle event's message — chain integrity must fail
        SealedAuditEvent tampered = sealed.get(1);
        AuditEvent mutated = AuditEvent.builder()
                .eventId(tampered.event().eventId())
                .type(tampered.event().type())
                .timestamp(tampered.event().timestamp())
                .correlationId(tampered.event().correlationId())
                .userId(tampered.event().userId())
                .operation(tampered.event().operation())
                .resource(tampered.event().resource())
                .outcome(tampered.event().outcome())
                .message("HACKED")
                .details(tampered.event().details() == null ? Map.of() : tampered.event().details())
                .metadata(tampered.event().metadata() == null ? Map.of() : tampered.event().metadata())
                .build();
        sealed.set(1, new SealedAuditEvent(
                mutated,
                tampered.chainIndex(),
                tampered.previousEventHash(),
                tampered.eventHash(),
                Optional.empty(),
                tampered.keyId()));

        assertThat(new HashChainAuditChain().verify(sealed)).isFalse();
    }

    @Test
    void verifyRejectsReordering() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c"))));

        // Swap last two — chain indexes and previous-hashes break
        SealedAuditEvent two = sealed.get(2);
        sealed.set(2, sealed.get(1));
        sealed.set(1, two);

        assertThat(new HashChainAuditChain().verify(sealed)).isFalse();
    }

    @Test
    void emptyChainVerifiesTrue() {
        assertThat(new HashChainAuditChain().verify(List.of())).isTrue();
    }

    @Test
    void withKeyProviderEverySealedEventCarriesAValidSignature() throws Exception {
        KeyProvider provider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(provider);

        List<SealedAuditEvent> sealed = List.of(chain.append(event("a")), chain.append(event("b")));

        assertThat(sealed).allSatisfy(entry -> {
            assertThat(entry.signature()).isPresent();
            assertThat(entry.keyId()).isEqualTo("audit-key-1");
        });
        assertThat(new HashChainAuditChain(provider).verify(sealed)).isTrue();
    }

    @Test
    void verifyRejectsATamperedSignature() throws Exception {
        KeyProvider provider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(provider);
        SealedAuditEvent signed = chain.append(event("a"));
        SealedAuditEvent forged = new SealedAuditEvent(
                signed.event(),
                signed.chainIndex(),
                signed.previousEventHash(),
                signed.eventHash(),
                Optional.of(Base64.getEncoder().encodeToString(new byte[64])),
                signed.keyId());

        assertThat(new HashChainAuditChain(provider).verify(List.of(forged))).isFalse();
    }

    @Test
    void verifyRejectsASignatureFromAnotherKey() throws Exception {
        KeyProvider signingProvider = keyProvider(newKeyPair(), "audit-key-1");
        KeyProvider otherProvider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(signingProvider);
        List<SealedAuditEvent> sealed = List.of(chain.append(event("a")), chain.append(event("b")));

        assertThat(new HashChainAuditChain(otherProvider).verify(sealed)).isFalse();
    }

    @Test
    void verifyRejectsAnUnsignedEventWhenAKeyProviderIsConfigured() throws Exception {
        KeyProvider provider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(provider);
        SealedAuditEvent signed = chain.append(event("a"));
        SealedAuditEvent stripped = new SealedAuditEvent(
                signed.event(),
                signed.chainIndex(),
                signed.previousEventHash(),
                signed.eventHash(),
                Optional.empty(),
                signed.keyId());

        assertThat(new HashChainAuditChain(provider).verify(List.of(stripped))).isFalse();
    }

    @Test
    void verifyRejectsASignedChainWithoutAKeyProvider() throws Exception {
        KeyProvider provider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(provider);
        List<SealedAuditEvent> sealed = List.of(chain.append(event("a")));

        assertThat(new HashChainAuditChain().verify(sealed)).isFalse();
    }

    @Test
    void verifyRejectsAChainSignedWithAnUnknownKeyId() throws Exception {
        KeyProvider provider = keyProvider(newKeyPair(), "audit-key-1");
        HashChainAuditChain chain = new HashChainAuditChain(provider);
        SealedAuditEvent signed = chain.append(event("a"));
        SealedAuditEvent unknownKey = new SealedAuditEvent(
                signed.event(),
                signed.chainIndex(),
                signed.previousEventHash(),
                signed.eventHash(),
                signed.signature(),
                "retired-key");

        assertThat(new HashChainAuditChain(provider).verify(List.of(unknownKey))).isFalse();
    }

    @Test
    void appendFailsWhenTheKeyProviderHasNoSigningKey() {
        KeyProvider provider = new KeyProvider() {
            @Override
            public SigningKey signingKey(String keyId) {
                return null;
            }

            @Override
            public VerificationKey verificationKey(String keyId) {
                return null;
            }

            @Override
            public String defaultSigningKeyId() {
                return "missing-key";
            }
        };
        HashChainAuditChain chain = new HashChainAuditChain(provider);

        assertThatThrownBy(() -> chain.append(event("a"))).isInstanceOf(IllegalStateException.class);
    }

    private static KeyPair newKeyPair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static KeyProvider keyProvider(KeyPair pair, String keyId) {
        SigningKey signingKey = Ed25519.signingKey(keyId, pair.getPrivate());
        VerificationKey verificationKey = Ed25519.verificationKey(keyId, pair.getPublic());
        return new KeyProvider() {
            @Override
            public SigningKey signingKey(String requested) {
                return keyId.equals(requested) ? signingKey : null;
            }

            @Override
            public VerificationKey verificationKey(String requested) {
                return keyId.equals(requested) ? verificationKey : null;
            }

            @Override
            public String defaultSigningKeyId() {
                return keyId;
            }
        };
    }
}
