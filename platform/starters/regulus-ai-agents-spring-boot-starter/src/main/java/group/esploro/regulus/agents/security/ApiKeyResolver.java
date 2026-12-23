package group.esploro.regulus.agents.security;

import java.util.Optional;

/**
 * Looks up the caller for a presented API key.
 *
 * <p>The default implementation, {@link HashedApiKeyStore}, checks the key against the SHA-256
 * digests in {@code regulus.ai.security.api-key.keys}. Declare your own bean of this type to check
 * keys against another store or gateway instead; the {@link ApiKeyFilter} still enforces expiry
 * and scopes on the principal you return.
 *
 * <p>Implementations must not log or keep the presented key, and should compare in constant time.
 */
@FunctionalInterface
public interface ApiKeyResolver {

    /**
     * @param presentedKey the key from the request header, never {@code null} or blank
     * @return the key's principal, or empty if the key is not known
     */
    Optional<ApiKeyPrincipal> resolve(String presentedKey);
}
