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
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/**
 * {@code regulus audit verify <chain.jsonl>}.
 *
 * <p>Reads a JSONL file where each line is a {@link SealedAuditEvent} (the
 * default logging sink format when audit integrity is enabled) and verifies
 * that the chain is intact: every event's {@code previousEventHash} matches
 * the predecessor's {@code eventHash}, every recomputed event hash matches,
 * and {@code chainIndex} is contiguous. When events carry per-event
 * signatures, pass {@code --public-key <pem>} with the Ed25519 public key so
 * the signatures are verified too; a signed chain verified without a key, or
 * an unsigned chain verified with a key, fails closed.
 *
 * <p>Exit codes: {@code 0} = chain verified; {@code 1} = chain tampered;
 * {@code 2} = file-system, public-key or parse error. Auditors run this against a copy
 * of the production audit log to confirm tamper-evidence offline.
 */
@Command(
        name = "verify",
        description = "Verify the integrity of a JSONL audit chain file.",
        mixinStandardHelpOptions = true)
public final class AuditVerifyCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "Path to a JSONL audit chain file (one SealedAuditEvent per line).")
    Path chainFile;

    @Option(names = "--public-key",
            description = "PEM-encoded Ed25519 public key that verifies the per-event signatures.")
    Path publicKeyFile;

    @Override
    public Integer call() {
        if (!Files.exists(chainFile)) {
            System.err.println("regulus audit verify: file not found: " + chainFile);
            return 2;
        }

        KeyProvider verificationKeys;
        try {
            verificationKeys = publicKeyFile == null ? null : verificationOnly(loadEd25519PublicKey(publicKeyFile));
        } catch (Exception e) {
            System.err.println("regulus audit verify: cannot read public key: " + e.getMessage());
            return 2;
        }

        ObjectMapper mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .addModule(new Jdk8Module())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .build();

        List<SealedAuditEvent> events = new ArrayList<>();
        try (var lines = Files.lines(chainFile)) {
            int lineNumber = 0;
            for (String line : (Iterable<String>) lines::iterator) {
                lineNumber++;
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                try {
                    events.add(mapper.readValue(trimmed, SealedAuditEvent.class));
                } catch (Exception e) {
                    System.err.println("regulus audit verify: failed to parse line "
                            + lineNumber + ": " + e.getMessage());
                    return 2;
                }
            }
        } catch (Exception e) {
            System.err.println("regulus audit verify: I/O error: " + e.getMessage());
            return 2;
        }

        boolean ok = new HashChainAuditChain(verificationKeys).verify(events);
        if (ok) {
            System.out.println("regulus audit verify: OK (" + events.size() + " events)");
            return 0;
        }
        System.out.println("regulus audit verify: FAILED — chain integrity broken");
        return 1;
    }

    private static VerificationKey loadEd25519PublicKey(Path pemFile) throws Exception {
        String base64 = Files.readAllLines(pemFile).stream()
                .filter(line -> !line.startsWith("-----"))
                .collect(Collectors.joining());
        PublicKey key = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        return Ed25519.verificationKey("audit-verify", key);
    }

    private static KeyProvider verificationOnly(VerificationKey verificationKey) {
        return new KeyProvider() {
            @Override
            public SigningKey signingKey(String keyId) {
                throw new UnsupportedOperationException("regulus audit verify only verifies signatures");
            }

            @Override
            public VerificationKey verificationKey(String keyId) {
                return verificationKey;
            }

            @Override
            public String defaultSigningKeyId() {
                return verificationKey.keyId();
            }
        };
    }
}
