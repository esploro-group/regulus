package group.esploro.regulus.llm.resilience;

import group.esploro.regulus.llm.LlmClient;
import group.esploro.regulus.llm.LlmRequest;
import group.esploro.regulus.llm.LlmResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Resilient wrapper for LLM clients with circuit breaker, retry, rate limiting, and timeout.
 * Protects against LLM provider failures and prevents cascade failures.
 *
 * <p>Each attempt runs on a bounded executor owned by this client and is bounded by
 * {@link ResilienceConfig#getTimeoutSeconds()}. An attempt that runs longer is cancelled
 * (its thread is interrupted) and fails with {@link LlmTimeoutException}. Call {@link #close()}
 * to shut the executor down; Spring does this for the auto-configured beans.
 */
public class ResilientLlmClient implements LlmClient, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ResilientLlmClient.class);

    /** Upper bound on delegate calls running at once; further attempts queue. */
    static final int MAX_CONCURRENT_CALLS = 64;

    private final LlmClient delegate;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final RateLimiter rateLimiter;
    private final TimeLimiter timeLimiter;
    private final ResilienceConfig config;
    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Duration attemptTimeout;

    public ResilientLlmClient(LlmClient delegate, ResilienceConfig config) {
        this(delegate, config, Duration.ofSeconds(config.getTimeoutSeconds()));
    }

    /** Lets tests use a sub-second attempt timeout; production code uses the config value. */
    ResilientLlmClient(LlmClient delegate, ResilienceConfig config, Duration attemptTimeout) {
        this.delegate = delegate;
        this.attemptTimeout = attemptTimeout;
        this.config = config;

        String name = delegate.getProviderName() + "-" + delegate.getModelName();

        // Circuit Breaker
        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
            .failureRateThreshold(config.getFailureRateThreshold())
            .slowCallRateThreshold(config.getSlowCallRateThreshold())
            .slowCallDurationThreshold(Duration.ofSeconds(config.getSlowCallDurationSeconds()))
            .waitDurationInOpenState(Duration.ofSeconds(config.getWaitDurationInOpenStateSeconds()))
            .permittedNumberOfCallsInHalfOpenState(config.getPermittedCallsInHalfOpenState())
            .minimumNumberOfCalls(config.getMinimumNumberOfCalls())
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(config.getSlidingWindowSize())
            .recordExceptions(Exception.class)
            .ignoreExceptions(IllegalArgumentException.class) // Don't count bad requests
            .build();

        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.of(cbConfig);
        this.circuitBreaker = cbRegistry.circuitBreaker(name);

        // Register event listeners
        circuitBreaker.getEventPublisher()
            .onStateTransition(event -> log.warn("Circuit breaker '{}' state transition: {} -> {}",
                name, event.getStateTransition().getFromState(), event.getStateTransition().getToState()))
            .onFailureRateExceeded(event -> log.error("Circuit breaker '{}' failure rate exceeded: {}%",
                name, event.getFailureRate()))
            .onSlowCallRateExceeded(event -> log.warn("Circuit breaker '{}' slow call rate exceeded: {}%",
                name, event.getSlowCallRate()));

        // Retry
        RetryConfig retryConfig = retryConfig(config);
        RetryRegistry retryRegistry = RetryRegistry.of(retryConfig);
        this.retry = retryRegistry.retry(name);

        retry.getEventPublisher()
            .onRetry(event -> log.warn("Retry '{}' attempt {} after failure: {}",
                name, event.getNumberOfRetryAttempts(), event.getLastThrowable().getMessage()));

        // Rate Limiter
        RateLimiterConfig rlConfig = RateLimiterConfig.custom()
            .limitRefreshPeriod(Duration.ofSeconds(config.getRateLimitRefreshPeriodSeconds()))
            .limitForPeriod(config.getRateLimitForPeriod())
            .timeoutDuration(Duration.ofSeconds(config.getRateLimitTimeoutSeconds()))
            .build();

        RateLimiterRegistry rlRegistry = RateLimiterRegistry.of(rlConfig);
        this.rateLimiter = rlRegistry.rateLimiter(name);

        // Time Limiter
        TimeLimiterConfig tlConfig = TimeLimiterConfig.custom()
            .timeoutDuration(attemptTimeout)
            .cancelRunningFuture(true)
            .build();

        this.timeLimiter = TimeLimiter.of(name, tlConfig);

        // Bounded executor for the blocking delegate calls. Threads are daemons so an attempt
        // whose provider ignores interruption cannot keep the JVM alive; idle threads time out.
        this.executor = new ThreadPoolExecutor(MAX_CONCURRENT_CALLS, MAX_CONCURRENT_CALLS,
            60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), daemonThreads("regulus-llm-" + name));
        this.executor.allowCoreThreadTimeOut(true);

        log.info("Created resilient LLM client wrapper for: {} (CB threshold: {}%, retries: {}, timeout: {}s)",
            name, config.getFailureRateThreshold(), config.getMaxRetryAttempts(), attemptTimeout.toMillis() / 1000.0);
    }

    static RetryConfig retryConfig(ResilienceConfig config) {
        return RetryConfig.custom()
                .maxAttempts(config.getMaxRetryAttempts())
                .intervalFunction(
                        IntervalFunction.ofExponentialBackoff(
                                config.getRetryWaitDurationMs(),
                                config.getRetryExponentialMultiplier()))
                .retryOnException(e -> isRetryable(e))
                .build();
    }

    /*
     * Decorator order, outermost first:
     *
     *   CircuitBreaker -> Retry -> RateLimiter -> TimeLimiter -> delegate (on the executor)
     *
     * The TimeLimiter is innermost, so the timeout bounds each attempt on its own, not the whole
     * retried call. A timed-out attempt throws LlmTimeoutException, which the Retry treats as
     * retryable; once attempts run out it reaches the CircuitBreaker and is recorded as a
     * failure. Each retry passes the RateLimiter again, and the CircuitBreaker sees one outcome
     * per caller request (after retries), as before.
     */
    @Override
    public LlmResponse generate(LlmRequest request) {
        ensureOpen();
        Supplier<LlmResponse> supplier = CircuitBreaker.decorateSupplier(circuitBreaker,
            Retry.decorateSupplier(retry,
                RateLimiter.decorateSupplier(rateLimiter,
                    () -> callWithTimeout(() -> delegate.generate(request), null))));

        try {
            return supplier.get();
        } catch (Exception e) {
            throw mapException(e);
        }
    }

    @Override
    public CompletableFuture<LlmResponse> generateAsync(LlmRequest request) {
        return CompletableFuture.supplyAsync(() -> generate(request));
    }

    @Override
    public LlmResponse generateStreaming(LlmRequest request, StreamingHandler handler) {
        ensureOpen();
        // Streaming has its own handling: circuit breaker, rate limiter and timeout, but no retry,
        // because tokens may already have reached the handler. After a timeout the handler gets
        // onError once with the LlmTimeoutException and no further callbacks from the delegate.
        GuardedStreamingHandler guarded = new GuardedStreamingHandler(handler);
        Supplier<LlmResponse> supplier = CircuitBreaker.decorateSupplier(circuitBreaker,
            RateLimiter.decorateSupplier(rateLimiter,
                () -> callWithTimeout(() -> delegate.generateStreaming(request, guarded), guarded)));

        try {
            return supplier.get();
        } catch (Exception e) {
            throw mapException(e);
        }
    }

    /**
     * Runs one attempt on the executor, waiting at most the configured timeout. On timeout the
     * attempt is cancelled with interruption and {@link LlmTimeoutException} is thrown.
     */
    private LlmResponse callWithTimeout(Supplier<LlmResponse> call, GuardedStreamingHandler streaming) {
        Future<LlmResponse> future;
        try {
            future = executor.submit(call::get);
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("Resilient LLM client for " + getProviderName() + " is closed", e);
        }
        try {
            // cancelRunningFuture(true): the TimeLimiter cancels the future on timeout.
            return timeLimiter.executeFutureSupplier(() -> future);
        } catch (TimeoutException e) {
            future.cancel(true); // already done by the TimeLimiter; harmless if repeated
            LlmTimeoutException timeout = new LlmTimeoutException(
                "LLM call to " + getProviderName() + " timed out after "
                    + attemptTimeout.toMillis() + " ms", e);
            if (streaming != null) {
                streaming.abandon(timeout);
            }
            throw timeout;
        } catch (InterruptedException e) {
            // The caller was interrupted while waiting: abandon the attempt as well.
            future.cancel(true);
            if (streaming != null) {
                streaming.abandon(e);
            }
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + getProviderName(), e);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("Resilient LLM client for " + getProviderName() + " is closed");
        }
    }

    /**
     * Shuts down the executor, interrupts any attempt still running and cancels queued ones.
     * Later calls fail with
     * {@link IllegalStateException}.
     */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            // Interrupt running attempts and cancel queued ones, so no caller waits on a task
            // that will never run.
            for (Runnable queued : executor.shutdownNow()) {
                if (queued instanceof Future<?> future) {
                    future.cancel(false);
                }
            }
        }
    }

    /** Whether the executor has finished shutting down; for tests. */
    boolean isTerminated(Duration wait) throws InterruptedException {
        return executor.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @Override
    public String getProviderName() {
        return delegate.getProviderName();
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean isAvailable() {
        // Check circuit breaker state
        CircuitBreaker.State state = circuitBreaker.getState();
        if (state == CircuitBreaker.State.OPEN) {
            log.debug("LLM client {} unavailable: circuit breaker OPEN", getProviderName());
            return false;
        }
        return delegate.isAvailable();
    }

    @Override
    public List<LlmClient.LlmCapability> getCapabilities() {
        return delegate.getCapabilities();
    }

    /**
     * Get current circuit breaker state.
     */
    public CircuitBreaker.State getCircuitBreakerState() {
        return circuitBreaker.getState();
    }

    /**
     * Get circuit breaker metrics.
     */
    public CircuitBreakerMetrics getMetrics() {
        CircuitBreaker.Metrics metrics = circuitBreaker.getMetrics();
        return new CircuitBreakerMetrics(
            metrics.getFailureRate(),
            metrics.getSlowCallRate(),
            metrics.getNumberOfSuccessfulCalls(),
            metrics.getNumberOfFailedCalls(),
            metrics.getNumberOfSlowCalls(),
            (int) metrics.getNumberOfNotPermittedCalls(),
            circuitBreaker.getState().name()
        );
    }

    /**
     * Reset circuit breaker (use with caution).
     */
    public void resetCircuitBreaker() {
        log.info("Resetting circuit breaker for: {}", getProviderName());
        circuitBreaker.reset();
    }

    private static boolean isRetryable(Throwable e) {
        // Retry on transient errors, not on client errors
        if (e instanceof IllegalArgumentException) {
            return false;
        }
        if (Thread.currentThread().isInterrupted()) {
            // The caller gave up: do not start another attempt.
            return false;
        }
        if (e instanceof TimeoutException || e instanceof LlmTimeoutException) {
            return true;
        }
        if (e.getMessage() != null) {
            String msg = e.getMessage().toLowerCase(Locale.ROOT);
            // Retry on rate limits, server errors, connection errors
            return msg.contains("rate limit") ||
                   msg.contains("429") ||
                   msg.contains("500") ||
                   msg.contains("502") ||
                   msg.contains("503") ||
                   msg.contains("504") ||
                   msg.contains("timeout") ||
                   msg.contains("connection");
        }
        return true; // Retry by default
    }

    private RuntimeException mapException(Exception e) {
        if (e instanceof io.github.resilience4j.circuitbreaker.CallNotPermittedException) {
            return new LlmCircuitBreakerOpenException(
                "Circuit breaker is open for " + getProviderName(), e);
        }
        if (e instanceof io.github.resilience4j.ratelimiter.RequestNotPermitted) {
            return new LlmRateLimitException(
                "Rate limit exceeded for " + getProviderName(), e);
        }
        if (e instanceof RuntimeException) {
            return (RuntimeException) e;
        }
        return new RuntimeException(e);
    }

    /**
     * Circuit breaker metrics snapshot.
     */
    public record CircuitBreakerMetrics(
        float failureRate,
        float slowCallRate,
        int successfulCalls,
        int failedCalls,
        int slowCalls,
        int notPermittedCalls,
        String state
    ) {}

    /**
     * Exception when circuit breaker is open.
     */
    public static class LlmCircuitBreakerOpenException extends RuntimeException {
        public LlmCircuitBreakerOpenException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Exception when an LLM call runs longer than the configured timeout.
     */
    public static class LlmTimeoutException extends RuntimeException {
        public LlmTimeoutException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Passes streaming callbacks through until the attempt is abandoned, then drops them, so a
     * cancelled delegate cannot keep writing to the caller's handler.
     */
    private static final class GuardedStreamingHandler implements StreamingHandler {
        private final StreamingHandler handler;
        private final AtomicBoolean abandoned = new AtomicBoolean();

        GuardedStreamingHandler(StreamingHandler handler) {
            this.handler = handler;
        }

        void abandon(Throwable cause) {
            if (abandoned.compareAndSet(false, true)) {
                handler.onError(cause);
            }
        }

        @Override
        public void onToken(String token) {
            if (!abandoned.get()) {
                handler.onToken(token);
            }
        }

        @Override
        public void onComplete(LlmResponse finalResponse) {
            if (!abandoned.get()) {
                handler.onComplete(finalResponse);
            }
        }

        @Override
        public void onError(Throwable error) {
            if (!abandoned.get()) {
                handler.onError(error);
            }
        }

        @Override
        public void onMetadata(StreamingMetadata metadata) {
            if (!abandoned.get()) {
                handler.onMetadata(metadata);
            }
        }
    }

    /**
     * Exception when rate limit is exceeded.
     */
    public static class LlmRateLimitException extends RuntimeException {
        public LlmRateLimitException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
