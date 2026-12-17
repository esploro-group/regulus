package group.esploro.regulus.grc.delivery;

import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Wraps a {@link GrcEvidenceAdapter} so evidence survives a receiver outage.
 *
 * <p>{@link #emit} first writes the envelope to the {@link EvidenceOutbox} and then makes one
 * delivery attempt:
 * <ul>
 *   <li>the receiver acknowledges it: the entry is removed from the outbox;</li>
 *   <li>the failure is transient (connection error, 429 or 5xx): the entry stays pending and is
 *       rescheduled for {@code max(backoff, Retry-After)}; {@code emit} returns normally so the
 *       agent invocation is not blocked;</li>
 *   <li>the failure is permanent (other 4xx) or the retry cap is reached: the entry moves to the
 *       dead-letter state, the dead-letter handler is notified, and the exception is rethrown so
 *       the caller sees the failure.</li>
 * </ul>
 *
 * <p>Pending entries are retried by {@link #drain()}, which the caller can invoke from its own
 * scheduler, or by {@link #start(Duration)} which runs it on a daemon thread. An entry with an
 * attempt in progress is skipped by other threads, so {@code emit} and a drain tick cannot send
 * the same evidence twice. Delivery is at-least-once: an entry is only removed after an
 * acknowledged attempt, so a crash between the receiver processing the request and
 * {@link EvidenceOutbox#markDelivered} re-delivers it once.
 */
@Slf4j
public final class ReliableEvidenceDelivery implements GrcEvidenceAdapter, AutoCloseable {

    private final GrcEvidenceAdapter delegate;
    private final EvidenceOutbox outbox;
    private final RetryPolicy policy;
    private final Clock clock;
    private final Consumer<DeadLetter> deadLetterHandler;
    private final ScheduledExecutorService scheduler;
    /** Outbox ids with an attempt in progress on some thread, so emit and a drain tick cannot both send. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public ReliableEvidenceDelivery(GrcEvidenceAdapter delegate, EvidenceOutbox outbox, RetryPolicy policy) {
        this(delegate, outbox, policy, Clock.systemUTC(), null);
    }

    public ReliableEvidenceDelivery(GrcEvidenceAdapter delegate, EvidenceOutbox outbox, RetryPolicy policy,
                                    Clock clock, Consumer<DeadLetter> deadLetterHandler) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.deadLetterHandler = Optional.ofNullable(deadLetterHandler).orElse(deadLetter -> { });
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "regulus-grc-outbox-" + delegate.vendorId());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public String vendorId() {
        return delegate.vendorId();
    }

    @Override
    public void healthCheck() {
        delegate.healthCheck();
    }

    @Override
    public void emit(GrcEvidenceEnvelope envelope) {
        String id = DeliveryOutcome.store(outbox, envelope);
        Optional<DeliveryOutcome> outcome = attemptIfFree(new OutboxEntry(id, envelope, 0, null), 1);
        if (outcome.isPresent() && outcome.get() instanceof DeliveryOutcome.DeadLettered deadLettered) {
            // Permanent failure or the cap is already reached: the caller must see it, as before.
            throw deadLettered.failure();
        }
    }

    /**
     * Retries every pending entry whose next attempt is due, once. Safe to call repeatedly and
     * concurrently with {@link #emit}; entries with an attempt in progress are skipped, a
     * transient failure is rescheduled, not thrown.
     */
    public void drain() {
        Instant now = clock.instant();
        outbox.pending().stream()
                .filter(entry -> isDue(entry, now))
                .map(entry -> attemptIfFree(entry, entry.attempts() + 1))
                .flatMap(Optional::stream)
                .forEach(outcome -> log.debug("{} outbox drain: {}", vendorId(), outcome));
    }

    /** Starts a background drain every {@code tick}. Call {@link #close()} to stop it. */
    public void start(Duration tick) {
        scheduler.scheduleWithFixedDelay(this::drainQuietly, tick.toMillis(), tick.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }

    private void drainQuietly() {
        try {
            drain();
        } catch (RuntimeException failure) {
            // A broken outbox must not kill the scheduler thread; the next tick tries again.
            log.warn("{} outbox drain failed; will retry on the next tick", vendorId(), failure);
        }
    }

    /**
     * Runs one attempt unless another thread (an {@link #emit} or an earlier drain tick) already
     * owns the entry. The guard is per process; the outbox operations themselves are safe
     * against a missing pending file, so a lost race is a no-op rather than a failure.
     */
    private Optional<DeliveryOutcome> attemptIfFree(OutboxEntry entry, int attempt) {
        if (!inFlight.add(entry.id())) {
            return Optional.empty();
        }
        try {
            // A drain can be working from a listing taken before the entry was delivered; only
            // send evidence that is still pending (the file outbox answers with one stat).
            return outbox.isPending(entry.id())
                    ? Optional.of(attempt(entry, attempt))
                    : Optional.empty();
        } finally {
            inFlight.remove(entry.id());
        }
    }

    private DeliveryOutcome attempt(OutboxEntry entry, int attempt) {
        try {
            delegate.emit(entry.envelope());
            outbox.markDelivered(entry.id());
            return new DeliveryOutcome.Delivered(entry.id());
        } catch (RuntimeException failure) {
            GrcDeliveryException deliveryFailure = failure instanceof GrcDeliveryException known
                    ? known
                    : GrcDeliveryException.transportFailure(delegate.vendorId(), failure);
            boolean retryLater = deliveryFailure.verdict() == GrcDeliveryException.Verdict.RETRYABLE
                    && attempt < policy.maxAttempts();
            return retryLater
                    ? reschedule(entry, attempt, deliveryFailure)
                    : deadLetter(entry, attempt, deliveryFailure);
        }
    }

    private DeliveryOutcome reschedule(OutboxEntry entry, int attempt, GrcDeliveryException failure) {
        Instant nextAttemptAt = clock.instant().plus(delayAfter(attempt, failure));
        outbox.reschedule(entry.id(), attempt, nextAttemptAt);
        log.warn("{} delivery attempt {}/{} failed ({}); next attempt at {}",
                vendorId(), attempt, policy.maxAttempts(), failure.getMessage(), nextAttemptAt);
        return new DeliveryOutcome.RetryScheduled(entry.id(), attempt, nextAttemptAt);
    }

    private DeliveryOutcome deadLetter(OutboxEntry entry, int attempt, GrcDeliveryException failure) {
        outbox.markDeadLettered(entry.id(), attempt, failure.getMessage());
        notifyDeadLetter(new DeadLetter(new OutboxEntry(entry.id(), entry.envelope(), attempt, null),
                failure.getMessage()));
        log.error("{} evidence {} dead-lettered after {} attempt(s): {}",
                vendorId(), entry.id(), attempt, failure.getMessage());
        return new DeliveryOutcome.DeadLettered(entry.id(), attempt, failure.getMessage(), failure);
    }

    private void notifyDeadLetter(DeadLetter deadLetter) {
        try {
            deadLetterHandler.accept(deadLetter);
        } catch (RuntimeException handlerFailure) {
            // The entry is already dead-lettered on disk; a failing audit hook must not lose it.
            log.error("{} dead-letter handler failed for {}", vendorId(), deadLetter.entry().id(), handlerFailure);
        }
    }

    private Duration delayAfter(int attempt, GrcDeliveryException failure) {
        return Stream.of(policy.backoffFor(attempt), Optional.ofNullable(failure.getRetryAfter()).orElse(Duration.ZERO))
                .max(Comparator.naturalOrder())
                .orElseGet(() -> policy.backoffFor(attempt));
    }

    private static boolean isDue(OutboxEntry entry, Instant now) {
        return Optional.ofNullable(entry.nextAttemptAt()).map(due -> !due.isAfter(now)).orElse(true);
    }
}
