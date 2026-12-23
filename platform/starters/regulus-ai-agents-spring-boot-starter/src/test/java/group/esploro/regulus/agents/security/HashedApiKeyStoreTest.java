package group.esploro.regulus.agents.security;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HashedApiKeyStoreTest {

    private static final String KEY = "k-7f3a9c1e5b2d4f6a8c0e1b3d5f7a9c2e";

    static SecurityProperties.ApiKeyEntry entry(String id, String sha256, List<String> scopes, Instant expiresAt) {
        SecurityProperties.ApiKeyEntry e = new SecurityProperties.ApiKeyEntry();
        e.setId(id);
        e.setSha256(sha256);
        e.setScopes(scopes);
        e.setExpiresAt(expiresAt);
        return e;
    }

    @Test
    void sha256HexMatchesKnownVector() {
        // SHA-256("abc")
        assertThat(HashedApiKeyStore.sha256Hex("abc"))
            .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void resolvesKeyByDigestAndReturnsIdAndScopes() {
        HashedApiKeyStore store = HashedApiKeyStore.from(
            List.of(entry("billing-svc", HashedApiKeyStore.sha256Hex(KEY), List.of("mcp:invoke"), null)),
            List.of());

        ApiKeyPrincipal principal = store.resolve(KEY).orElseThrow();
        assertThat(principal.id()).isEqualTo("billing-svc");
        assertThat(principal.scopes()).containsExactly("mcp:invoke");
        assertThat(store.resolve(KEY + "x")).isEmpty();
        assertThat(store.resolve("")).isEmpty();
    }

    @Test
    void acceptsUppercaseDigest() {
        HashedApiKeyStore store = HashedApiKeyStore.from(
            List.of(entry("a", HashedApiKeyStore.sha256Hex(KEY).toUpperCase(), List.of(), null)), List.of());
        assertThat(store.resolve(KEY)).isPresent();
    }

    @Test
    void legacyPlaintextKeysAreHashedAndGetAdmin() {
        HashedApiKeyStore store = HashedApiKeyStore.from(List.of(), List.of("old-one", "old-two"));
        ApiKeyPrincipal principal = store.resolve("old-two").orElseThrow();
        assertThat(principal.id()).isEqualTo("legacy-1");
        assertThat(principal.hasScope("mcp:invoke")).isTrue();
        assertThat(principal.hasScope("anything")).isTrue();
    }

    @Test
    void rejectsMalformedConfiguration() {
        assertThatThrownBy(() -> HashedApiKeyStore.from(List.of(entry(null, HashedApiKeyStore.sha256Hex(KEY), List.of(), null)), List.of()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("id is required");
        assertThatThrownBy(() -> HashedApiKeyStore.from(List.of(entry("a", "not-hex", List.of(), null)), List.of()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("sha256");
        assertThatThrownBy(() -> HashedApiKeyStore.from(List.of(
                entry("a", HashedApiKeyStore.sha256Hex("one"), List.of(), null),
                entry("a", HashedApiKeyStore.sha256Hex("two"), List.of(), null)), List.of()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("duplicate API key id");
        assertThatThrownBy(() -> HashedApiKeyStore.from(List.of(
                entry("a", HashedApiKeyStore.sha256Hex("one"), List.of(), null),
                entry("b", HashedApiKeyStore.sha256Hex("one"), List.of(), null)), List.of()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("configured twice");
    }

    @Test
    void expiryIsInclusiveOfTheInstant() {
        Instant at = Instant.parse("2027-01-01T00:00:00Z");
        ApiKeyPrincipal p = new ApiKeyPrincipal("a", java.util.Set.of(), at);
        assertThat(p.isExpired(at.minusSeconds(1))).isFalse();
        assertThat(p.isExpired(at)).isTrue();
        assertThat(new ApiKeyPrincipal("b", null, null).isExpired(at)).isFalse();
    }
}
