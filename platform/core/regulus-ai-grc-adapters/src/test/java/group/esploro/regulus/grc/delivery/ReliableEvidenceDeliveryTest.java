package group.esploro.regulus.grc.delivery;

import group.esploro.regulus.grc.GrcDeliveryException;
import group.esploro.regulus.grc.GrcEvidenceAdapter;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReliableEvidenceDeliveryTest {

    private static final Instant START = Instant.parse("2026-12-18T10:00:00Z");

    @TempDir
    Path root;

    private final MutableClock clock = new MutableClock(START);
    private final RetryPolicy fastPolicy = new RetryPolicy(3, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0);

    private FileEvidenceOutbox outbox() {
        // a fresh instance over the same directory reads the persisted state
        return new FileEvidenceOutbox(root, clock);
    }

    private ReliableEvidenceDelivery delivery(GrcEvidenceAdapter delegate, RetryPolicy policy) {
        return new ReliableEvidenceDelivery(delegate, outbox(), policy, clock, null);
    }

    @Test
    void successfulDeliveryLeavesTheOutboxEmpty() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        assertThat(receiver.delivered).containsExactly("EV-1");
        assertThat(outbox().pending()).isEmpty();
    }

    @Test
    void transientFailureIsStoredRescheduledAndNotThrown() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        // the caller is not blocked by a receiver outage
        assertThat(outbox().pending()).hasSize(1);
        OutboxEntry entry = outbox().pending().get(0);
        assertThat(entry.attempts()).isEqualTo(1);
        assertThat(entry.nextAttemptAt()).isEqualTo(START.plusSeconds(1));
    }

    @Test
    void drainWaitsForTheBackoffAndDeliversExactlyOnce() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);
        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        // not due yet: the receiver is not called again
        delivery.drain();
        assertThat(receiver.attempts()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        delivery.drain();
        delivery.drain();

        assertThat(receiver.delivered).containsExactly("EV-1");
        assertThat(receiver.attempts()).isEqualTo(2);
        assertThat(outbox().pending()).isEmpty();
    }

    @Test
    void backoffGrowsExponentially() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        ReliableEvidenceDelivery delivery = delivery(receiver,
                new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0));

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));   // attempt 1 fails, wait 1s
        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(1));

        clock.advance(Duration.ofSeconds(1));
        delivery.drain();                                         // attempt 2 fails, wait 2s
        assertThat(outbox().pending().get(0).attempts()).isEqualTo(2);
        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(3));

        clock.advance(Duration.ofSeconds(2));
        delivery.drain();                                         // attempt 3 fails, wait 4s
        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(7));

        clock.advance(Duration.ofSeconds(4));
        delivery.drain();                                         // attempt 4 fails, wait 8s
        assertThat(outbox().pending().get(0).attempts()).isEqualTo(4);
        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(15));
    }

    @Test
    void retryAfterHeaderWinsOverTheBackoffWhenItIsLonger() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("rate limited", 429, Duration.ofSeconds(120), null));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(120));
        clock.advance(Duration.ofSeconds(119));
        delivery.drain();
        assertThat(receiver.attempts()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(1));
        delivery.drain();
        assertThat(receiver.delivered).containsExactly("EV-1");
    }

    @Test
    void retryAfterShorterThanTheBackoffDoesNotShortenIt() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("rate limited", 429, Duration.ofMillis(100), null));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        assertThat(outbox().pending().get(0).nextAttemptAt()).isEqualTo(START.plusSeconds(1));
    }

    @Test
    void serverErrorReachingTheRetryCapDeadLettersAndReportsTheHandler() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        for (int i = 0; i < 10; i++) {
            receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        }
        List<DeadLetter> reported = new CopyOnWriteArrayList<>();
        FileEvidenceOutbox outbox = outbox();
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                receiver, outbox, fastPolicy, clock, reported::add);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));   // attempt 1, transient -> pending
        assertThat(reported).isEmpty();
        clock.advance(Duration.ofSeconds(1));
        delivery.drain();                                         // attempt 2
        assertThat(outbox.pending()).hasSize(1);
        clock.advance(Duration.ofSeconds(2));
        delivery.drain();                                         // attempt 3 == cap -> dead-letter

        assertThat(outbox.pending()).isEmpty();
        assertThat(outbox.deadLetters()).singleElement().satisfies(letter -> {
            assertThat(letter.entry().envelope().eventId()).isEqualTo("EV-1");
            assertThat(letter.entry().attempts()).isEqualTo(3);
            assertThat(letter.reason()).contains("503");
        });
        assertThat(reported).hasSize(1);
        // a further drain does not retry a dead-lettered entry
        delivery.drain();
        assertThat(receiver.attempts()).isEqualTo(3);
    }

    @Test
    void permanentFailureDeadLettersImmediatelyAndIsRethrown() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("401", 401, null, null));
        List<DeadLetter> reported = new ArrayList<>();
        FileEvidenceOutbox outbox = outbox();
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                receiver, outbox, fastPolicy, clock, reported::add);

        assertThatThrownBy(() -> delivery.emit(FileEvidenceOutboxTest.envelope("EV-1")))
                .isInstanceOfSatisfying(GrcDeliveryException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(401));

        assertThat(receiver.attempts()).isEqualTo(1);
        assertThat(outbox.pending()).isEmpty();
        assertThat(outbox.deadLetters()).hasSize(1);
        assertThat(reported).hasSize(1);
    }

    @Test
    void transportFailureIsRetryableAndBecomesTheCauseChain() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        receiver.failures.add(new GrcDeliveryException("connection refused", 0, null, new IOException("refused")));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));

        assertThat(outbox().pending()).hasSize(1);
        assertThat(outbox().pending().get(0).attempts()).isEqualTo(1);
    }

    @Test
    void pendingEntrySurvivesARestartAndTheNewInstanceDeliversIt() {
        RecordingAdapter down = new RecordingAdapter("servicenow-irm") {
            @Override
            public void emit(GrcEvidenceEnvelope envelope) {
                throw new GrcDeliveryException("connection refused", 0, null, new IOException("refused"));
            }
        };
        new ReliableEvidenceDelivery(down, outbox(), fastPolicy, clock, null)
                .emit(FileEvidenceOutboxTest.envelope("EV-1"));

        // process restarts: a brand new outbox + delivery over the same directory
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        ReliableEvidenceDelivery restarted = delivery(receiver, fastPolicy);
        assertThat(outbox().pending()).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        restarted.drain();

        assertThat(receiver.delivered).containsExactly("EV-1");
        assertThat(outbox().pending()).isEmpty();
    }

    @Test
    void aDrainTickWhileEmitIsInFlightDoesNotDeliverTheSameEntryTwice() throws Exception {
        CountDownLatch attemptStarted = new CountDownLatch(1);
        CountDownLatch releaseAttempt = new CountDownLatch(1);
        AtomicInteger deliveries = new AtomicInteger();
        GrcEvidenceAdapter slowReceiver = new GrcEvidenceAdapter() {
            @Override
            public String vendorId() {
                return "servicenow-irm";
            }

            @Override
            public void emit(GrcEvidenceEnvelope envelope) {
                deliveries.incrementAndGet();
                attemptStarted.countDown();
                try {
                    releaseAttempt.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                slowReceiver, outbox(), fastPolicy, clock, null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> emit = executor.submit(() -> delivery.emit(FileEvidenceOutboxTest.envelope("EV-1")));
            assertThat(attemptStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // the entry is stored and due, but emit's own attempt is still in flight on another thread
            assertThat(outbox().pending()).hasSize(1);
            delivery.drain();
            delivery.drain();

            releaseAttempt.countDown();
            emit.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(deliveries).hasValue(1);
        assertThat(outbox().pending()).isEmpty();
    }

    @Test
    void aDrainWithAListingTakenBeforeDeliveryDoesNotResendTheEntry() {
        RecordingAdapter receiver = new RecordingAdapter("servicenow-irm");
        StaleListingOutbox outbox = new StaleListingOutbox(outbox());
        ReliableEvidenceDelivery delivery = new ReliableEvidenceDelivery(
                receiver, outbox, fastPolicy, clock, null);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));  // stored, listed by the drain, delivered
        delivery.drain();                                        // the stale listing still names EV-1

        assertThat(receiver.attempts()).isEqualTo(1);
        assertThat(outbox().pending()).isEmpty();
    }

    @Test
    void severalOutagesDeliverEveryEventOnceReceiverIsBack() {
        // flaky receiver: fails the first two calls, then accepts everything
        RecordingAdapter receiver = new RecordingAdapter("webhook");
        receiver.failures.add(new GrcDeliveryException("down", 0, null, new IOException("refused")));
        receiver.failures.add(new GrcDeliveryException("503", 503, null, null));
        ReliableEvidenceDelivery delivery = delivery(receiver, fastPolicy);

        delivery.emit(FileEvidenceOutboxTest.envelope("EV-1"));
        delivery.emit(FileEvidenceOutboxTest.envelope("EV-2"));
        delivery.emit(FileEvidenceOutboxTest.envelope("EV-3"));

        for (int i = 0; i < 4; i++) {
            clock.advance(Duration.ofMinutes(1));
            delivery.drain();
        }

        assertThat(receiver.delivered).containsExactlyInAnyOrder("EV-1", "EV-2", "EV-3");
        assertThat(receiver.delivered).hasSize(3);
        assertThat(outbox().pending()).isEmpty();
        assertThat(outbox().deadLetters()).isEmpty();
    }

    /**
     * Serves the pending list captured right after {@code store}, like a drain that listed an
     * entry before emit's own attempt finished. Every other call goes to the real outbox.
     */
    private static final class StaleListingOutbox implements EvidenceOutbox {

        private final EvidenceOutbox delegate;
        private List<OutboxEntry> listing;

        StaleListingOutbox(EvidenceOutbox delegate) {
            this.delegate = delegate;
        }

        @Override
        public String store(GrcEvidenceEnvelope envelope) {
            String id = delegate.store(envelope);
            listing = delegate.pending();
            return id;
        }

        @Override
        public List<OutboxEntry> pending() {
            return listing == null ? delegate.pending() : listing;
        }

        @Override
        public boolean isPending(String id) {
            return delegate.isPending(id);
        }

        @Override
        public void reschedule(String id, int attempts, Instant nextAttemptAt) {
            delegate.reschedule(id, attempts, nextAttemptAt);
        }

        @Override
        public void markDelivered(String id) {
            delegate.markDelivered(id);
        }

        @Override
        public void markDeadLettered(String id, int attempts, String reason) {
            delegate.markDeadLettered(id, attempts, reason);
        }

        @Override
        public List<DeadLetter> deadLetters() {
            return delegate.deadLetters();
        }
    }

    /** A stub receiver that records what was delivered and replays queued failures first. */
    private static class RecordingAdapter implements GrcEvidenceAdapter {

        private final String vendorId;
        final List<GrcDeliveryException> failures = new ArrayList<>();
        final List<String> delivered = new ArrayList<>();
        int attempts;

        RecordingAdapter(String vendorId) {
            this.vendorId = vendorId;
        }

        @Override
        public String vendorId() {
            return vendorId;
        }

        @Override
        public void emit(GrcEvidenceEnvelope envelope) {
            attempts++;
            if (!failures.isEmpty()) {
                throw failures.remove(0);
            }
            delivered.add(envelope.eventId());
        }

        int attempts() {
            return attempts;
        }
    }
}
