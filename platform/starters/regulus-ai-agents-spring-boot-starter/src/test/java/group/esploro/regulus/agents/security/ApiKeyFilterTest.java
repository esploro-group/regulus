package group.esploro.regulus.agents.security;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLogger;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static group.esploro.regulus.agents.security.HashedApiKeyStoreTest.entry;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ApiKeyFilterTest {

    private static final String MCP_KEY = "mcp-key-SENTINEL-4b1e9d7c2a6f8e3d";
    private static final String A2A_KEY = "a2a-key-SENTINEL-9c3e7a1d5b8f2e4c";
    private static final String EXPIRED_KEY = "old-key-SENTINEL-2f8d4b6a1c9e3d7f";
    private static final String LEGACY_KEY = "legacy-key-SENTINEL-6e2a8c4f1d7b9e3a";
    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private ApiKeyFilter filter() {
        HashedApiKeyStore store = HashedApiKeyStore.from(List.of(
                entry("mcp-client", HashedApiKeyStore.sha256Hex(MCP_KEY), List.of("mcp:invoke"), null),
                entry("a2a-client", HashedApiKeyStore.sha256Hex(A2A_KEY), List.of("a2a:invoke"),
                    NOW.plusSeconds(3600)),
                entry("retired", HashedApiKeyStore.sha256Hex(EXPIRED_KEY), List.of("mcp:invoke"),
                    NOW.minusSeconds(1))),
            List.of(LEGACY_KEY));
        return new ApiKeyFilter("X-API-Key", store, new SecurityProperties.ApiKeyConfig().getScopeRules(),
            Set.of("/actuator/health"), clock);
    }

    private static MockHttpServletRequest request(String path, String key) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        if (key != null) {
            request.addHeader("X-API-Key", key);
        }
        return request;
    }

    private record Outcome(MockHttpServletResponse response, boolean passed, Map<String, String> mdc) {
    }

    private Outcome run(ApiKeyFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();
        Map<String, String> seen = new HashMap<>();
        FilterChain chain = (req, res) -> {
            passed.set(true);
            Map<String, String> ctx = MDC.getCopyOfContextMap();
            if (ctx != null) {
                seen.putAll(ctx);
            }
        };
        filter.doFilter(request, response, chain);
        return new Outcome(response, passed.get(), seen);
    }

    @Test
    void missingKeyIs401() throws Exception {
        Outcome o = run(filter(), request("/mcp", null));
        assertThat(o.passed()).isFalse();
        assertThat(o.response().getStatus()).isEqualTo(401);
    }

    @Test
    void unknownKeyIs403() throws Exception {
        Outcome o = run(filter(), request("/mcp", "not-a-configured-key"));
        assertThat(o.passed()).isFalse();
        assertThat(o.response().getStatus()).isEqualTo(403);
    }

    @Test
    void expiredKeyIsRejected() throws Exception {
        Outcome o = run(filter(), request("/mcp", EXPIRED_KEY));
        assertThat(o.passed()).isFalse();
        assertThat(o.response().getStatus()).isEqualTo(403);
    }

    @Test
    void keyWithScopePassesAndSetsKeyIdAsPrincipal() throws Exception {
        MockHttpServletRequest request = request("/mcp", MCP_KEY);
        Outcome o = run(filter(), request);
        assertThat(o.passed()).isTrue();
        assertThat(o.response().getStatus()).isEqualTo(200);
        assertThat(o.mdc()).containsEntry("authSubject", "api-key:mcp-client")
            .containsEntry("apiKeyId", "mcp-client");
        assertThat(request.getAttribute(ApiKeyFilter.ATTR_API_KEY_ID)).isEqualTo("mcp-client");
        assertThat(request.getAttribute(ApiKeyFilter.ATTR_SUBJECT)).isEqualTo("api-key:mcp-client");
        // MDC is cleaned up after the request
        assertThat(MDC.get("authSubject")).isNull();
        assertThat(MDC.get("apiKeyId")).isNull();
    }

    @Test
    void keyWithoutRequiredScopeIs403() throws Exception {
        Outcome toA2a = run(filter(), request("/a2a/stream/tasks/send", MCP_KEY));
        assertThat(toA2a.passed()).isFalse();
        assertThat(toA2a.response().getStatus()).isEqualTo(403);
        assertThat(toA2a.response().getContentAsString()).contains("INSUFFICIENT_SCOPE");

        Outcome toMcp = run(filter(), request("/mcp/stream/tools/call", A2A_KEY));
        assertThat(toMcp.response().getStatus()).isEqualTo(403);

        Outcome toAdmin = run(filter(), request("/actuator/env", MCP_KEY));
        assertThat(toAdmin.response().getStatus()).isEqualTo(403);

        Outcome a2aOk = run(filter(), request("/tasks", A2A_KEY));
        assertThat(a2aOk.passed()).isTrue();
    }

    @Test
    void pathsWithoutARuleNeedOnlyAValidKey() throws Exception {
        assertThat(run(filter(), request("/api/agents/run", A2A_KEY)).passed()).isTrue();
    }

    @Test
    void excludedPathsSkipAuthentication() throws Exception {
        assertThat(run(filter(), request("/actuator/health", null)).passed()).isTrue();
    }

    @Test
    void deprecatedPlaintextKeyStillWorksEverywhere() throws Exception {
        Outcome o = run(filter(), request("/actuator/env", LEGACY_KEY));
        assertThat(o.passed()).isTrue();
        assertThat(o.mdc()).containsEntry("apiKeyId", "legacy-0");
    }

    @Test
    void deprecatedConstructorStillAcceptsPlaintextKeys() throws Exception {
        @SuppressWarnings("deprecation")
        ApiKeyFilter legacy = new ApiKeyFilter("X-API-Key", Set.of(LEGACY_KEY), Set.of());
        assertThat(run(legacy, request("/mcp", LEGACY_KEY)).passed()).isTrue();
        assertThat(run(legacy, request("/mcp", "other")).response().getStatus()).isEqualTo(403);
    }

    @Test
    void customResolverIsUsedAndScopesStillEnforced() throws Exception {
        ApiKeyResolver resolver = key -> "gateway-key".equals(key)
            ? Optional.of(new ApiKeyPrincipal("gw", Set.of("a2a:invoke"), null))
            : Optional.empty();
        ApiKeyFilter f = new ApiKeyFilter("X-API-Key", resolver,
            new SecurityProperties.ApiKeyConfig().getScopeRules(), Set.of(), clock);
        assertThat(run(f, request("/a2a/x", "gateway-key")).passed()).isTrue();
        assertThat(run(f, request("/mcp", "gateway-key")).response().getStatus()).isEqualTo(403);
    }

    @Test
    void auditEventsDuringTheRequestNameTheKeyIdNeverTheKey(CapturedOutput output) throws Exception {
        List<AuditEvent> recorded = new ArrayList<>();
        AuditLogger auditLogger = new AuditLogger();
        auditLogger.addSink(recorded::add);

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter().doFilter(request("/mcp", MCP_KEY), response, (req, res) ->
            auditLogger.log(AuditEvent.builder()
                .type(AuditEvent.EventType.MCP_CALL)
                .correlationId("corr-1")
                .operation("mcp.tools.call")
                .build()));

        assertThat(recorded).hasSize(1);
        AuditEvent event = recorded.get(0);
        assertThat(event.userId()).isEqualTo("api-key:mcp-client");
        assertThat(event.metadata()).containsEntry("apiKeyId", "mcp-client");

        // A rejected request logs the key id at most, never a key
        run(filter(), request("/a2a/x", MCP_KEY));
        run(filter(), request("/mcp", EXPIRED_KEY));
        assertThat(output.getAll()).contains("keyId=mcp-client").contains("keyId=retired")
            .doesNotContain(MCP_KEY, EXPIRED_KEY, A2A_KEY, LEGACY_KEY);
    }
}
