package group.esploro.regulus.identity.service.workload;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import group.esploro.regulus.identity.spi.AuthenticationException;
import group.esploro.regulus.identity.spi.RequestContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Servlet filter that authenticates service callers presenting a
 * Google-signed workload identity token as {@code Authorization: Bearer}.
 *
 * <p>Runs after the mTLS filter and before the OIDC Spring Security filter
 * ({@link #ORDER}). Requests whose bearer token is not routed to
 * {@link WorkloadIdentityAdapter} pass through untouched so the human OIDC
 * path can authenticate them. If an identity is already bound the filter
 * does nothing.
 */
@Order(WorkloadSecurityContextFilter.ORDER)
public final class WorkloadSecurityContextFilter extends OncePerRequestFilter {

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

    private static final Logger log = LoggerFactory.getLogger(WorkloadSecurityContextFilter.class);

    private final WorkloadIdentityAdapter adapter;

    public WorkloadSecurityContextFilter(WorkloadIdentityAdapter adapter) {
        this.adapter = adapter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (IdentityHolder.get().isPresent()) {
            chain.doFilter(request, response);
            return;
        }

        RequestContext context = new RequestContext(
                request.getScheme(), headersOf(request), Optional.empty(), Map.of());
        if (!adapter.recognizes(context)) {
            chain.doFilter(request, response);
            return;
        }

        try {
            Identity identity = adapter.authenticate(context);
            IdentityHolder.set(identity);
        } catch (AuthenticationException e) {
            log.warn("Workload identity adapter rejected the bearer token: {}", e.getMessage());
            reject(response);
            return;
        }

        try {
            chain.doFilter(request, response);
        } finally {
            IdentityHolder.clear();
        }
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"identity_rejected\"}");
    }

    private static Map<String, String> headersOf(HttpServletRequest request) {
        Map<String, String> out = new HashMap<>();
        var names = request.getHeaderNames();
        if (names == null) {
            return Map.of();
        }
        for (String name : Collections.list(names)) {
            String value = request.getHeader(name);
            if (value != null) {
                out.put(name.toLowerCase(), value);
            }
        }
        return Map.copyOf(out);
    }
}
