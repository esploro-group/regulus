package group.esploro.regulus.llm.resilience;

import group.esploro.regulus.llm.LlmClient;
import group.esploro.regulus.llm.LlmRequest;
import group.esploro.regulus.llm.LlmResponse;
import group.esploro.regulus.llm.LlmResponse.TokenUsage;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The attempt timeout: a delegate that blocks is cancelled after the configured timeout, the
 * timeout is retried, and it counts as a circuit breaker failure.
 */
class ResilientLlmClientTimeoutTest {

    /** Short attempt timeout so the tests stay fast. */
    private static final Duration TIMEOUT = Duration.ofMillis(100);
    /** Generous bound for the delegate thread to react to an interrupt. */
    private static final long REACT_SECONDS = 5;

    private static final LlmRequest REQUEST = LlmRequest.builder().prompt("hi").build();

    private ResilientLlmClient client;

    @AfterEach
    void closeClient() {
        if (client != null) {
            client.close();
        }
    }

    @Test
    void timedOutAttemptIsCancelledAndRetried() throws Exception {
        BlockingClient delegate = new BlockingClient(1);
        client = new ResilientLlmClient(delegate, config(3), TIMEOUT);

        LlmResponse response = client.generate(REQUEST);

        assertThat(response.content()).isEqualTo("ok");
        assertThat(delegate.calls.get()).isEqualTo(2);
        assertThat(delegate.interrupted.await(REACT_SECONDS, TimeUnit.SECONDS))
            .as("the timed-out attempt's thread is interrupted")
            .isTrue();
        assertThat(client.getMetrics().successfulCalls()).isEqualTo(1);
        assertThat(client.getMetrics().failedCalls()).isZero();
    }

    @Test
    void timeoutOnEveryAttemptFailsWithLlmTimeoutException() throws Exception {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        client = new ResilientLlmClient(delegate, config(3), TIMEOUT);

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.generate(REQUEST))
            .isInstanceOf(ResilientLlmClient.LlmTimeoutException.class)
            .hasMessageContaining("timed out after 100 ms")
            .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(delegate.calls.get()).isEqualTo(3);
        assertThat(elapsed).as("three bounded attempts, not a hang").isLessThan(Duration.ofSeconds(REACT_SECONDS));
        assertThat(delegate.awaitInterrupts(3)).as("every timed-out attempt is interrupted").isTrue();
        assertThat(client.getMetrics().failedCalls()).isEqualTo(1);
    }

    @Test
    void timeoutsOpenTheCircuitBreaker() {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        ResilienceConfig config = ResilienceConfig.builder()
            .maxRetryAttempts(1)
            .minimumNumberOfCalls(2)
            .slidingWindowSize(2)
            .build();
        client = new ResilientLlmClient(delegate, config, TIMEOUT);

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> client.generate(REQUEST))
                .isInstanceOf(ResilientLlmClient.LlmTimeoutException.class);
        }

        assertThat(client.getCircuitBreakerState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThatThrownBy(() -> client.generate(REQUEST))
            .isInstanceOf(ResilientLlmClient.LlmCircuitBreakerOpenException.class);
        assertThat(delegate.calls.get()).isEqualTo(2);
    }

    @Test
    void fastCallIsUnaffected() {
        BlockingClient delegate = new BlockingClient(0);
        client = new ResilientLlmClient(delegate, config(3), TIMEOUT);

        LlmResponse response = client.generate(REQUEST);

        assertThat(response.content()).isEqualTo("ok");
        assertThat(delegate.calls.get()).isEqualTo(1);
        assertThat(delegate.interruptedCount()).isZero();
    }

    @Test
    void defaultConstructorUsesConfiguredTimeoutSeconds() {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        client = new ResilientLlmClient(delegate, ResilienceConfig.builder()
            .maxRetryAttempts(1)
            .timeoutSeconds(1)
            .build());

        assertThatThrownBy(() -> client.generate(REQUEST))
            .isInstanceOf(ResilientLlmClient.LlmTimeoutException.class)
            .hasMessageContaining("timed out after 1000 ms");
    }

    @Test
    void asyncCallTimesOutToo() {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        client = new ResilientLlmClient(delegate, config(1), TIMEOUT);

        CompletableFuture<LlmResponse> future = client.generateAsync(REQUEST);

        assertThatThrownBy(() -> future.get(REACT_SECONDS, TimeUnit.SECONDS))
            .hasCauseInstanceOf(ResilientLlmClient.LlmTimeoutException.class);
    }

    @Test
    void streamingTimeoutNotifiesHandlerOnceAndDropsLateCallbacks() throws Exception {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        client = new ResilientLlmClient(delegate, config(3), TIMEOUT);
        RecordingHandler handler = new RecordingHandler();

        assertThatThrownBy(() -> client.generateStreaming(REQUEST, handler))
            .isInstanceOf(ResilientLlmClient.LlmTimeoutException.class);
        assertThat(delegate.finished.await(REACT_SECONDS, TimeUnit.SECONDS)).isTrue();

        assertThat(delegate.calls.get()).as("streaming is not retried").isEqualTo(1);
        assertThat(handler.tokens).containsExactly("early");
        assertThat(handler.errors).singleElement()
            .isInstanceOf(ResilientLlmClient.LlmTimeoutException.class);
        assertThat(client.getMetrics().failedCalls()).isEqualTo(1);
    }

    @Test
    void closeInterruptsRunningCallsAndShutsDownTheExecutor() throws Exception {
        BlockingClient delegate = new BlockingClient(Integer.MAX_VALUE);
        client = new ResilientLlmClient(delegate, config(1), Duration.ofSeconds(30));

        CompletableFuture<LlmResponse> pending = CompletableFuture.supplyAsync(() -> client.generate(REQUEST));
        assertThat(delegate.started.await(REACT_SECONDS, TimeUnit.SECONDS)).isTrue();

        client.close();

        assertThat(delegate.interrupted.await(REACT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(client.isTerminated(Duration.ofSeconds(REACT_SECONDS))).isTrue();
        assertThatThrownBy(() -> pending.get(REACT_SECONDS, TimeUnit.SECONDS))
            .as("the waiting caller is released, not left blocked")
            .isInstanceOf(java.util.concurrent.ExecutionException.class);
        assertThatThrownBy(() -> client.generate(REQUEST))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("closed");
    }

    private static ResilienceConfig config(int attempts) {
        return ResilienceConfig.builder()
            .maxRetryAttempts(attempts)
            .retryWaitDurationMs(1)
            .build();
    }

    /**
     * Blocks the first {@code blockingCalls} calls until interrupted, then answers at once.
     * A blocked streaming call emits one token first and, once interrupted, tries to emit a
     * late token and an error, as a provider would.
     */
    private static final class BlockingClient implements LlmClient {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        final List<Integer> interruptedCalls = new CopyOnWriteArrayList<>();
        private final int blockingCalls;
        private final CountDownLatch never = new CountDownLatch(1);

        BlockingClient(int blockingCalls) {
            this.blockingCalls = blockingCalls;
        }

        int interruptedCount() {
            return interruptedCalls.size();
        }

        /** Waits, with a bound, until {@code n} blocked calls have seen their interrupt. */
        boolean awaitInterrupts(int n) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(REACT_SECONDS);
            while (interruptedCalls.size() < n && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            return interruptedCalls.size() == n;
        }

        /** Returns true if this call blocked and was interrupted. */
        private boolean blockIfNeeded(int call) {
            started.countDown();
            if (call > blockingCalls) {
                return false;
            }
            try {
                never.await();
                throw new AssertionError("unreachable");
            } catch (InterruptedException e) {
                interruptedCalls.add(call);
                interrupted.countDown();
                return true;
            }
        }

        @Override
        public LlmResponse generate(LlmRequest request) {
            if (blockIfNeeded(calls.incrementAndGet())) {
                throw new IllegalStateException("interrupted");
            }
            return ok();
        }

        @Override
        public CompletableFuture<LlmResponse> generateAsync(LlmRequest request) {
            return CompletableFuture.completedFuture(generate(request));
        }

        @Override
        public LlmResponse generateStreaming(LlmRequest request, StreamingHandler handler) {
            try {
                handler.onToken("early");
                if (blockIfNeeded(calls.incrementAndGet())) {
                    handler.onToken("late");
                    handler.onError(new InterruptedException("late"));
                    return LlmResponse.error(request.id(), "stub", "interrupted");
                }
                return ok();
            } finally {
                finished.countDown();
            }
        }

        private static LlmResponse ok() {
            return LlmResponse.success("req-1", "ok", TokenUsage.of(1, 1), "stub", "stub-model", Duration.ZERO);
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

    private static final class RecordingHandler implements LlmClient.StreamingHandler {
        final List<String> tokens = new CopyOnWriteArrayList<>();
        final List<Throwable> errors = new CopyOnWriteArrayList<>();

        @Override
        public void onToken(String token) {
            tokens.add(token);
        }

        @Override
        public void onError(Throwable error) {
            errors.add(error);
        }
    }
}
