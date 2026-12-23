package group.esploro.regulus.llm.router;

import group.esploro.regulus.llm.LlmClient;
import group.esploro.regulus.llm.LlmRequest;
import group.esploro.regulus.llm.LlmResponse;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link LlmRouter} with the {@link LlmRouter.RoutingStrategy#ROUND_ROBIN} strategy.
 */
class LlmRouterTest {

    private static LlmClient availableProvider(String name) {
        LlmClient client = mock(LlmClient.class);
        when(client.isAvailable()).thenReturn(true);
        when(client.generate(any(LlmRequest.class))).thenAnswer(invocation -> {
            LlmRequest request = invocation.getArgument(0);
            return LlmResponse.success(request.id(), "response from " + name,
                    LlmResponse.TokenUsage.zero(), name, "test-model", Duration.ZERO);
        });
        return client;
    }

    private static LlmClient failingProvider(String name) {
        LlmClient client = mock(LlmClient.class);
        when(client.isAvailable()).thenReturn(true);
        when(client.generate(any(LlmRequest.class))).thenAnswer(invocation -> {
            LlmRequest request = invocation.getArgument(0);
            return LlmResponse.error(request.id(), name, "simulated failure");
        });
        return client;
    }

    private static LlmClient unavailableProvider() {
        LlmClient client = mock(LlmClient.class);
        when(client.isAvailable()).thenReturn(false);
        return client;
    }

    private static Map<String, LlmClient> providersOf(LlmClient alpha, LlmClient beta, LlmClient gamma) {
        Map<String, LlmClient> providers = new LinkedHashMap<>();
        providers.put("alpha", alpha);
        providers.put("beta", beta);
        providers.put("gamma", gamma);
        return providers;
    }

    private static LlmRouter roundRobinRouter(Map<String, LlmClient> providers) {
        return new LlmRouter(providers, "alpha", List.of("beta", "gamma"),
                LlmRouter.RoutingStrategy.ROUND_ROBIN);
    }

    private static List<String> servedBy(LlmRouter router, int calls) {
        List<String> served = new ArrayList<>();
        for (int i = 0; i < calls; i++) {
            LlmResponse response = router.generate(LlmRequest.builder().prompt("hello").build());
            assertThat(response.success()).isTrue();
            served.add(response.provider());
        }
        return served;
    }

    @Test
    void roundRobinRotatesThroughAvailableProviders() {
        LlmRouter router = roundRobinRouter(providersOf(
                availableProvider("alpha"), availableProvider("beta"), availableProvider("gamma")));

        assertThat(servedBy(router, 6))
                .containsExactly("alpha", "beta", "gamma", "alpha", "beta", "gamma");
    }

    @Test
    void roundRobinKeepsRoutingWhenCounterWrapsPastIntegerMaxValue() {
        LlmRouter router = roundRobinRouter(providersOf(
                availableProvider("alpha"), availableProvider("beta"), availableProvider("gamma")));
        router.setRoundRobinIndex(Integer.MAX_VALUE);

        // The counter wraps to Integer.MIN_VALUE on the second call. Math.floorMod keeps the
        // starting index within 0..size-1, so every call succeeds. Because 2^32 mod 3 == 1, the
        // starting index repeats once at the wrap boundary; the rotation is correct from then on.
        assertThat(servedBy(router, 6))
                .containsExactly("beta", "beta", "gamma", "alpha", "beta", "gamma");
    }

    @Test
    void roundRobinSkipsUnavailableProviders() {
        LlmClient beta = unavailableProvider();
        LlmRouter router = roundRobinRouter(providersOf(
                availableProvider("alpha"), beta, availableProvider("gamma")));

        assertThat(servedBy(router, 4))
                .containsExactly("alpha", "gamma", "alpha", "gamma");
        verify(beta, never()).generate(any(LlmRequest.class));
    }

    @Test
    void roundRobinFallsBackToNextProviderWhenOneFails() {
        LlmRouter router = roundRobinRouter(providersOf(
                failingProvider("alpha"), availableProvider("beta"), availableProvider("gamma")));

        // The first call starts at alpha, which fails; the router falls back to beta.
        assertThat(servedBy(router, 1)).containsExactly("beta");
    }

    @Test
    void roundRobinReturnsErrorWhenNoProviderIsAvailable() {
        LlmRouter router = roundRobinRouter(providersOf(
                unavailableProvider(), unavailableProvider(), unavailableProvider()));

        LlmResponse response = router.generate(LlmRequest.builder().prompt("hello").build());

        assertThat(response.success()).isFalse();
        assertThat(response.errorMessage()).isEqualTo("All providers failed or unavailable");
    }
}
