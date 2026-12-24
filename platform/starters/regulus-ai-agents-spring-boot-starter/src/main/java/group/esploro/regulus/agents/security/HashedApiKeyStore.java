package group.esploro.regulus.agents.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Default {@link ApiKeyResolver}: holds only the SHA-256 digest of each key.
 *
 * <p>A presented key is hashed and compared with every configured digest using
 * {@link MessageDigest#isEqual(byte[], byte[])}, without stopping at the first match, so the time
 * taken does not depend on which entry (if any) matches.
 *
 * <p>A plain SHA-256 is enough here because API keys are meant to be long random values (for
 * example 32 random bytes); it is not suitable for low-entropy, human-chosen secrets.
 */
public final class HashedApiKeyStore implements ApiKeyResolver {

    private static final HexFormat HEX = HexFormat.of();

    private final List<Entry> entries;

    private HashedApiKeyStore(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    /**
     * Builds a store from configured key entries and, for backward compatibility, from the
     * deprecated plaintext {@code valid-keys} list. Legacy keys are hashed on load, get the ids
     * {@code legacy-0}, {@code legacy-1}, ... and the {@code admin} scope, so they keep the
     * access they had before scopes existed.
     *
     * @throws IllegalStateException if an entry has no id, a malformed digest, or repeats an id
     *                               or digest
     */
    public static HashedApiKeyStore from(List<SecurityProperties.ApiKeyEntry> keys, List<String> legacyKeys) {
        List<Entry> entries = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> digests = new HashSet<>();

        if (keys != null) {
            for (int i = 0; i < keys.size(); i++) {
                SecurityProperties.ApiKeyEntry key = keys.get(i);
                String where = "regulus.ai.security.api-key.keys[" + i + "]";
                if (key == null || key.getId() == null || key.getId().isBlank()) {
                    throw new IllegalStateException(where + ".id is required");
                }
                byte[] digest = parseDigest(where, key.getSha256());
                add(entries, ids, digests, where,
                        new ApiKeyPrincipal(key.getId().trim(), new HashSet<>(key.getScopes()), key.getExpiresAt()),
                        digest);
            }
        }
        if (legacyKeys != null) {
            for (int i = 0; i < legacyKeys.size(); i++) {
                String legacy = legacyKeys.get(i);
                if (legacy == null || legacy.isBlank()) {
                    continue;
                }
                String where = "regulus.ai.security.api-key.valid-keys[" + i + "]";
                add(entries, ids, digests, where,
                        new ApiKeyPrincipal("legacy-" + i, Set.of(ApiKeyPrincipal.ADMIN_SCOPE), null),
                        sha256(legacy));
            }
        }
        return new HashedApiKeyStore(entries);
    }

    private static void add(List<Entry> entries, Set<String> ids, Set<String> digests, String where,
                            ApiKeyPrincipal principal, byte[] digest) {
        if (!ids.add(principal.id())) {
            throw new IllegalStateException(where + ": duplicate API key id '" + principal.id() + "'");
        }
        if (!digests.add(HEX.formatHex(digest))) {
            throw new IllegalStateException(where + ": the same key is configured twice (id '"
                    + principal.id() + "')");
        }
        entries.add(new Entry(principal, digest));
    }

    private static byte[] parseDigest(String where, String hex) {
        if (hex == null || !hex.trim().matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalStateException(where + ".sha256 must be the 64-character hex SHA-256 of the key");
        }
        return HEX.parseHex(hex.trim().toLowerCase(Locale.ROOT));
    }

    /** Number of configured keys. */
    public int size() {
        return entries.size();
    }

    @Override
    public Optional<ApiKeyPrincipal> resolve(String presentedKey) {
        if (presentedKey == null) {
            return Optional.empty();
        }
        byte[] presented = sha256(presentedKey);
        ApiKeyPrincipal match = null;
        // Compare against every entry, without an early exit.
        for (Entry entry : entries) {
            if (MessageDigest.isEqual(presented, entry.digest()) && match == null) {
                match = entry.principal();
            }
        }
        return Optional.ofNullable(match);
    }

    /** SHA-256 of {@code key} (UTF-8) as lowercase hex: the value to put in {@code keys[].sha256}. */
    public static String sha256Hex(String key) {
        return HEX.formatHex(sha256(key));
    }

    static byte[] sha256(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private record Entry(ApiKeyPrincipal principal, byte[] digest) {
    }
}
