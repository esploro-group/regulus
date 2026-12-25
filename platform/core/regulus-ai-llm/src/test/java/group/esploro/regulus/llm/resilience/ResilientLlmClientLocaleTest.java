package group.esploro.regulus.llm.resilience;

import group.esploro.regulus.llm.LlmClient;
import group.esploro.regulus.llm.LlmRequest;
import group.esploro.regulus.llm.LlmResponse;
import group.esploro.regulus.llm.LlmResponse.TokenUsage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class ResilientLlmClientLocaleTest {

    private Locale originalLocale;

    @BeforeEach
    void setTurkishLocale() {
        originalLocale = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(originalLocale);
    }

    @Test
    void retriesUpperCaseTimeoutUnderTurkishLocale() {
        AtomicInteger calls = new AtomicInteger();
        LlmClient delegate = new StubClient(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new RuntimeException("TIMEOUT waiting for response");
            }
            return LlmResponse.success("req-1", "ok", TokenUsage.of(1, 1), "stub", "stub-model", Duration.ZERO);
        });
        ResilientLlmClient client = new ResilientLlmClient(delegate, ResilienceConfig.builder()
            .maxRetryAttempts(3)
            .retryWaitDurationMs(1)
            .build());

        LlmResponse response = client.generate(LlmRequest.builder().prompt("hi").build());

        assertThat(response.content()).isEqualTo("ok");
        assertThat(calls.get()).isEqualTo(2);
    }

    private record StubClient(Supplier<LlmResponse> behaviour) implements LlmClient {
        @Override
        public LlmResponse generate(LlmRequest request) {
            return behaviour.get();
        }

        @Override
        public CompletableFuture<LlmResponse> generateAsync(LlmRequest request) {
            return CompletableFuture.completedFuture(behaviour.get());
        }

        @Override
        public LlmResponse generateStreaming(LlmRequest request, StreamingHandler handler) {
            return behaviour.get();
        }

        @Override
        public String getProviderName() {
            return "stub";
        }

        @Override
        public String getModelName() {
            return "stub-model";
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public List<LlmCapability> getCapabilities() {
            return List.of();
        }
    }
}
