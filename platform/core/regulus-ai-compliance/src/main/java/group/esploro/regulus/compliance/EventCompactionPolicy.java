package group.esploro.regulus.compliance;

import java.time.Duration;
import java.util.Objects;

/**
 * Retention window applied to events by {@code RegulusRetentionEventCompactor}.
 *
 * <p>Regulations have different ideas about how long an audit trail must be
 * kept and how aggressively older events can be summarised. GDPR Art. 5(1)(e)
 * pushes for storage limitation; FCA SYSC 9 and DORA Art. 12 push for long
 * retention of ICT incident records. Each profile picks the longer of any
 * conflicting requirements it owns; the composite picks the longer across
 * profiles.
 *
 * @param fullEventRetention how long to keep raw events before any summarisation.
 * @param summaryRetention   the total age, counted from the event, after which events are
 *                           dropped (must not be shorter than {@code fullEventRetention}).
 * @param erasureSupported   whether per-subject erasure (GDPR Art. 17) is honoured
 *                           during the retention window.
 */
public record EventCompactionPolicy(
        Duration fullEventRetention,
        Duration summaryRetention,
        boolean erasureSupported) {

    public EventCompactionPolicy {
        Objects.requireNonNull(fullEventRetention, "fullEventRetention");
        Objects.requireNonNull(summaryRetention, "summaryRetention");
        if (fullEventRetention.isNegative()) {
            throw new IllegalArgumentException(
                    "fullEventRetention must not be negative: " + fullEventRetention);
        }
        if (summaryRetention.isNegative()) {
            throw new IllegalArgumentException(
                    "summaryRetention must not be negative: " + summaryRetention);
        }
        if (summaryRetention.compareTo(fullEventRetention) < 0) {
            throw new IllegalArgumentException(
                    "summaryRetention must not be shorter than fullEventRetention: "
                            + summaryRetention + " < " + fullEventRetention);
        }
    }

    /** Sensible default when no regulation has spoken yet. */
    public static EventCompactionPolicy unconstrained() {
        return new EventCompactionPolicy(Duration.ofDays(90), Duration.ofDays(365), true);
    }
}
