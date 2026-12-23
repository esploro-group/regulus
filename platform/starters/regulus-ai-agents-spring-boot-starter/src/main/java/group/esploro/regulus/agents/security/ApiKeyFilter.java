package group.esploro.regulus.agents.security;

import group.esploro.regulus.observability.audit.AuditLogger;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Servlet filter for API key authentication.
 *
 * <p>The presented key is checked by an {@link ApiKeyResolver} (by default a
 * {@link HashedApiKeyStore}, which holds only SHA-256 digests and compares in constant time).
 * Expired keys are rejected, and the key must hold the scope that the first matching
 * {@link SecurityProperties.ScopeRule} names for the path, or the request gets 403.
 *
 * <p>On success the key's id (never the key) becomes the caller's identity for the request: it is
 * put in the MDC as {@value #MDC_AUTH_SUBJECT} ({@code api-key:<id>}) and {@value #MDC_API_KEY_ID},
 * which the audit logger records on events that do not name a user, and in the request attributes
 * {@value #ATTR_SUBJECT}, {@value #ATTR_API_KEY_ID} and {@value #ATTR_SCOPES}.
 */
public class ApiKeyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyFilter.class);

    /** MDC key for the authenticated caller, shared with the OAuth2 filter. */
    public static final String MDC_AUTH_SUBJECT = AuditLogger.MDC_AUTH_SUBJECT;
    /** MDC key for the id of the API key that authenticated the request. */
    public static final String MDC_API_KEY_ID = AuditLogger.MDC_API_KEY_ID;
    /** Request attribute for the authenticated caller, shared with the OAuth2 filter. */
    public static final String ATTR_SUBJECT = "authenticated.subject";
    /** Request attribute for the id of the API key that authenticated the request. */
    public static final String ATTR_API_KEY_ID = "authenticated.apiKeyId";
    /** Request attribute for the scopes of the API key that authenticated the request. */
    public static final String ATTR_SCOPES = "authenticated.scopes";
    /** Prefix of the subject for API-key callers. */
    public static final String SUBJECT_PREFIX = "api-key:";

    private final String headerName;
    private final ApiKeyResolver resolver;
    private final List<SecurityProperties.ScopeRule> scopeRules;
    private final Set<String> excludedPaths;
    private final Clock clock;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public ApiKeyFilter(String headerName, ApiKeyResolver resolver,
                        List<SecurityProperties.ScopeRule> scopeRules, Set<String> excludedPaths,
                        Clock clock) {
        this.headerName = headerName;
        this.resolver = resolver;
        this.scopeRules = scopeRules == null ? List.of() : new ArrayList<>(scopeRules);
        this.excludedPaths = excludedPaths;
        this.clock = clock;
        log.info("API key filter initialized (header={}, resolver={}, scopeRules={}, excluded={})",
            headerName, resolver.getClass().getSimpleName(), this.scopeRules.size(), excludedPaths);
    }

    /**
     * Plaintext-key constructor kept for source compatibility. Each key is hashed on load and
     * gets the {@code admin} scope, as before scopes existed.
     *
     * @deprecated use {@link #ApiKeyFilter(String, ApiKeyResolver, List, Set, Clock)}.
     */
    @Deprecated
    public ApiKeyFilter(String headerName, Set<String> validKeys, Set<String> excludedPaths) {
        this(headerName, HashedApiKeyStore.from(List.of(), new ArrayList<>(validKeys)), List.of(),
            excludedPaths, Clock.systemUTC());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String path = request.getRequestURI();

        // Skip authentication for excluded paths
        if (isExcluded(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String apiKey = request.getHeader(headerName);

        if (apiKey == null || apiKey.isBlank()) {
            log.warn("Missing API key for request: {} {}", request.getMethod(), path);
            reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Missing API key", "UNAUTHORIZED");
            return;
        }

        Optional<ApiKeyPrincipal> resolved = resolver.resolve(apiKey);
        if (resolved.isEmpty()) {
            log.warn("Invalid API key for request: {} {}", request.getMethod(), path);
            reject(response, HttpServletResponse.SC_FORBIDDEN, "Invalid API key", "FORBIDDEN");
            return;
        }

        ApiKeyPrincipal principal = resolved.get();
        if (principal.isExpired(clock.instant())) {
            log.warn("Expired API key (keyId={}) for request: {} {}", principal.id(), request.getMethod(), path);
            reject(response, HttpServletResponse.SC_FORBIDDEN, "Invalid API key", "FORBIDDEN");
            return;
        }

        String requiredScope = requiredScope(path);
        if (!principal.hasScope(requiredScope)) {
            log.warn("API key (keyId={}) lacks scope {} for request: {} {}",
                principal.id(), requiredScope, request.getMethod(), path);
            reject(response, HttpServletResponse.SC_FORBIDDEN, "API key lacks required scope",
                "INSUFFICIENT_SCOPE");
            return;
        }

        String subject = SUBJECT_PREFIX + principal.id();
        request.setAttribute(ATTR_SUBJECT, subject);
        request.setAttribute(ATTR_API_KEY_ID, principal.id());
        request.setAttribute(ATTR_SCOPES, principal.scopes());

        String previousSubject = MDC.get(MDC_AUTH_SUBJECT);
        String previousKeyId = MDC.get(MDC_API_KEY_ID);
        MDC.put(MDC_AUTH_SUBJECT, subject);
        MDC.put(MDC_API_KEY_ID, principal.id());
        try {
            log.debug("API key validated (keyId={}) for request: {} {}", principal.id(), request.getMethod(), path);
            filterChain.doFilter(request, response);
        } finally {
            restore(MDC_AUTH_SUBJECT, previousSubject);
            restore(MDC_API_KEY_ID, previousKeyId);
        }
    }

    /** The scope the first matching rule names for {@code path}, or {@code null} if none matches. */
    String requiredScope(String path) {
        for (SecurityProperties.ScopeRule rule : scopeRules) {
            if (rule.getPath() != null && pathMatcher.match(rule.getPath(), path)) {
                return rule.getScope();
            }
        }
        return null;
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    private static void reject(HttpServletResponse response, int status, String error, String code)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + error + "\",\"code\":\"" + code + "\"}");
    }

    private boolean isExcluded(String path) {
        return excludedPaths.stream().anyMatch(excluded -> {
            if (excluded.endsWith("*")) {
                return path.startsWith(excluded.substring(0, excluded.length() - 1));
            }
            return path.equals(excluded);
        });
    }
}
