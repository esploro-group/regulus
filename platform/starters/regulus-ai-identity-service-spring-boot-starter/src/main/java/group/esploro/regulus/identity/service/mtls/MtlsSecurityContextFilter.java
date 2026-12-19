package group.esploro.regulus.identity.service.mtls;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import group.esploro.regulus.identity.mtls.MtlsIdentityAdapter;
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
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Servlet filter that hands the certificate chain the servlet container
 * verified for this connection ({@code jakarta.servlet.request.X509Certificate})
 * to the {@link MtlsIdentityAdapter} and binds the minted Identity to
 * {@link IdentityHolder} for the request thread.
 *
 * <p>Runs before the other identity filters ({@link #ORDER}); requests
 * without a client certificate pass through untouched so weaker adapters
 * can authenticate them. If an identity is already bound the filter does
 * nothing.
 */
@Order(MtlsSecurityContextFilter.ORDER)
public final class MtlsSecurityContextFilter extends OncePerRequestFilter {

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    private static final Logger log = LoggerFactory.getLogger(MtlsSecurityContextFilter.class);

    private final MtlsIdentityAdapter adapter;

    public MtlsSecurityContextFilter(MtlsIdentityAdapter adapter) {
        this.adapter = adapter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (IdentityHolder.get().isPresent()) {
            chain.doFilter(request, response);
            return;
        }
        Object attribute = request.getAttribute("jakarta.servlet.request.X509Certificate");
        if (!(attribute instanceof X509Certificate[] certificates) || certificates.length == 0) {
            chain.doFilter(request, response);
            return;
        }

        RequestContext context = new RequestContext(
                request.getScheme(), headersOf(request), Optional.of(certificates), Map.of());
        try {
            Identity identity = adapter.authenticate(context);
            IdentityHolder.set(identity);
        } catch (AuthenticationException e) {
            log.warn("mTLS identity adapter rejected the client certificate: {}", e.getMessage());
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
