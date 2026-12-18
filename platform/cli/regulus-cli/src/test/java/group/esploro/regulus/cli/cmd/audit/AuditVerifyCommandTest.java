package group.esploro.regulus.cli.cmd.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.identity.crypto.Ed25519;
import group.esploro.regulus.identity.crypto.KeyProvider;
import group.esploro.regulus.identity.crypto.SigningKey;
import group.esploro.regulus.identity.crypto.VerificationKey;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AuditVerifyCommandTest {

    private final ObjectMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(new Jdk8Module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .build();

    private AuditEvent event(String suffix) {
        return AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-" + suffix)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message(suffix)
                .build();
    }

    private Path writeChain(Path dir, List<SealedAuditEvent> events) throws Exception {
        Path file = dir.resolve("chain.jsonl");
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            for (SealedAuditEvent ev : events) {
                w.println(mapper.writeValueAsString(ev));
            }
        }
        return file;
    }

    @Test
    void intactChainReturnsZero(@TempDir Path tmp) throws Exception {
        HashChainAuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> events = List.of(chain.append(event("a")), chain.append(event("b")));
        Path file = writeChain(tmp, events);

        int code = new CommandLine(new AuditVerifyCommand()).execute(file.toString());
        assertThat(code).isEqualTo(0);
    }

    @Test
    void tamperedChainReturnsOne(@TempDir Path tmp) throws Exception {
        HashChainAuditChain chain = new HashChainAuditChain();
        SealedAuditEvent ev1 = chain.append(event("a"));
        SealedAuditEvent ev2 = chain.append(event("b"));
        // Forge a wrong eventHash on the second one
        SealedAuditEvent forged = new SealedAuditEvent(
                ev2.event(), ev2.chainIndex(), ev2.previousEventHash(),
                "0".repeat(64), Optional.empty(), ev2.keyId());
        Path file = writeChain(tmp, List.of(ev1, forged));

        int code = new CommandLine(new AuditVerifyCommand()).execute(file.toString());
        assertThat(code).isEqualTo(1);
    }

    @Test
    void missingFileReturnsTwo(@TempDir Path tmp) {
        int code = new CommandLine(new AuditVerifyCommand())
                .execute(tmp.resolve("nope.jsonl").toString());
        assertThat(code).isEqualTo(2);
    }

    @Test
    void signedChainVerifiesWithThePublicKey(@TempDir Path tmp) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        HashChainAuditChain chain = new HashChainAuditChain(keyProvider(pair, "audit-key"));
        List<SealedAuditEvent> events = List.of(chain.append(event("a")), chain.append(event("b")));
        Path file = writeChain(tmp, events);
        Path publicKey = writePublicKey(tmp, pair);

        int code = new CommandLine(new AuditVerifyCommand())
                .execute(file.toString(), "--public-key", publicKey.toString());

        assertThat(code).isEqualTo(0);
    }

    @Test
    void signedChainWithATamperedSignatureReturnsOne(@TempDir Path tmp) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        HashChainAuditChain chain = new HashChainAuditChain(keyProvider(pair, "audit-key"));
        SealedAuditEvent signed = chain.append(event("a"));
        SealedAuditEvent forged = new SealedAuditEvent(
                signed.event(), signed.chainIndex(), signed.previousEventHash(), signed.eventHash(),
                Optional.of(Base64.getEncoder().encodeToString(new byte[64])), signed.keyId());
        Path file = writeChain(tmp, List.of(forged));
        Path publicKey = writePublicKey(tmp, pair);

        int code = new CommandLine(new AuditVerifyCommand())
                .execute(file.toString(), "--public-key", publicKey.toString());

        assertThat(code).isEqualTo(1);
    }

    @Test
    void signedChainWithoutAPublicKeyReturnsOne(@TempDir Path tmp) throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        HashChainAuditChain chain = new HashChainAuditChain(keyProvider(pair, "audit-key"));
        Path file = writeChain(tmp, List.of(chain.append(event("a"))));

        int code = new CommandLine(new AuditVerifyCommand()).execute(file.toString());

        assertThat(code).isEqualTo(1);
    }

    private static Path writePublicKey(Path dir, KeyPair pair) throws Exception {
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        Path file = dir.resolve("audit-public.pem");
        Files.writeString(file, pem);
        return file;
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
