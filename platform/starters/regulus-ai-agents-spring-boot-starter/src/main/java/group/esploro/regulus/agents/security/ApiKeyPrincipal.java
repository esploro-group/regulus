package group.esploro.regulus.agents.security;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * The caller behind an accepted API key: its configured id, its scopes and its optional expiry.
 * Never holds the key itself, so it is safe to log, put in the MDC and record in audit events.
 *
 * @param id        the key's configured id, used as the caller's identity
 * @param scopes    what the key may do; {@link #ADMIN_SCOPE} grants every scope
 * @param expiresAt when the key stops working, or {@code null} for no expiry
 */
public record ApiKeyPrincipal(String id, Set<String> scopes, Instant expiresAt) {

    /** Scope that grants every other scope. */
    public static final String ADMIN_SCOPE = "admin";

    public ApiKeyPrincipal {
        Objects.requireNonNull(id, "id");
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
    }

    /** Whether this key may act under {@code scope}. A {@code null} scope needs no grant. */
    public boolean hasScope(String scope) {
        return scope == null || scopes.contains(ADMIN_SCOPE) || scopes.contains(scope);
    }

    /** Whether the key has expired at {@code now}. */
    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }
}
