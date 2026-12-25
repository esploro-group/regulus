package group.esploro.regulus.adk.plugins;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-local kill-switch state. Suitable for development and tests; real
 * deployments substitute a persistent store via {@link RegulusKillSwitchPlugin#withStore},
 * for example {@link FileKillSwitchStore}.
 */
public final class InMemoryKillSwitchStore implements KillSwitchStore {

    private final ConcurrentHashMap<String, State> states = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryKillSwitchStore() {
        this(Clock.systemUTC());
    }

    /** Takes activation times from {@code clock} (for tests). */
    InMemoryKillSwitchStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean isActive(String scope) {
        State s = states.get(scope);
        return s != null && s.active;
    }

    @Override
    public Optional<KillSwitchStatus> status(String scope) {
        State s = states.get(scope);
        if (s == null || !s.active) return Optional.empty();
        return Optional.of(new KillSwitchStatus(scope, s.activatedBy, s.activationReason, s.activatedAt));
    }

    @Override
    public void activate(String scope, String operator, String reason) {
        states.put(scope, new State(true, operator, reason, Instant.now(clock), null));
    }

    @Override
    public boolean requestDeactivate(String scope, String operator, String reason) {
        State current = states.get(scope);
        if (current == null || !current.active) return true;
        states.put(scope, new State(true, current.activatedBy, current.activationReason,
                current.activatedAt, operator));
        return false;
    }

    @Override
    public void confirmDeactivate(String scope, String confirmingOperator) {
        State current = states.get(scope);
        if (current == null || !current.active) return;
        if (current.pendingDeactivateBy == null) {
            throw new IllegalStateException("No pending deactivation request for " + scope);
        }
        if (current.pendingDeactivateBy.equals(confirmingOperator)) {
            throw new IllegalStateException("Confirming operator must differ from requester");
        }
        states.put(scope, new State(false, null, null, null, null));
    }

    private record State(boolean active, String activatedBy, String activationReason,
                         Instant activatedAt, String pendingDeactivateBy) {}
}
