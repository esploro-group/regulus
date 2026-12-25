package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryKillSwitchStoreTest {

    private InMemoryKillSwitchStore store;

    @BeforeEach
    void setUp() {
        store = new InMemoryKillSwitchStore();
    }

    @Test
    void activateMakesScopeActive() {
        assertThat(store.isActive("agents/x")).isFalse();
        store.activate("agents/x", "ops-A", "drill");
        assertThat(store.isActive("agents/x")).isTrue();
    }

    @Test
    void deactivateRequestDoesNotImmediatelyDeactivate() {
        store.activate("agents/x", "ops-A", "drill");
        boolean immediate = store.requestDeactivate("agents/x", "ops-B", "drill cleanup");
        assertThat(immediate).isFalse();
        assertThat(store.isActive("agents/x")).isTrue();
    }

    @Test
    void confirmDeactivateLiftsTheSwitch() {
        store.activate("agents/x", "ops-A", "drill");
        store.requestDeactivate("agents/x", "ops-B", "drill cleanup");
        store.confirmDeactivate("agents/x", "ops-C");
        assertThat(store.isActive("agents/x")).isFalse();
    }

    @Test
    void sameOperatorCannotBothRequestAndConfirm() {
        store.activate("agents/x", "ops-A", "drill");
        store.requestDeactivate("agents/x", "ops-B", "drill cleanup");
        assertThatThrownBy(() -> store.confirmDeactivate("agents/x", "ops-B"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Confirming operator must differ");
    }

    @Test
    void confirmWithoutPendingRequestThrows() {
        store.activate("agents/x", "ops-A", "drill");
        assertThatThrownBy(() -> store.confirmDeactivate("agents/x", "ops-B"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No pending deactivation");
    }

    @Test
    void requestOnInactiveScopeReturnsTrue() {
        // Nothing to deactivate; the call is a no-op that returns "applied".
        assertThat(store.requestDeactivate("agents/x", "ops-B", "noop")).isTrue();
    }

    private static final Instant T0 = Instant.parse("2026-12-25T03:00:00Z");

    @Test
    void statusIsEmptyForAScopeThatWasNeverActivated() {
        assertThat(store.status("agents/x")).isEmpty();
    }

    @Test
    void statusReportsWhoWhyAndWhen() {
        InMemoryKillSwitchStore timed = new InMemoryKillSwitchStore(new SettableClock(T0));
        timed.activate("agents/x", "ops-A", "drill");

        assertThat(timed.status("agents/x"))
                .contains(new KillSwitchStatus("agents/x", "ops-A", "drill", T0));
    }

    @Test
    void statusKeepsTheActivatorWhileADeactivationIsPending() {
        SettableClock clock = new SettableClock(T0);
        InMemoryKillSwitchStore timed = new InMemoryKillSwitchStore(clock);
        timed.activate("agents/x", "ops-A", "drill");
        clock.set(T0.plusSeconds(60));
        timed.requestDeactivate("agents/x", "ops-B", "drill cleanup");

        assertThat(timed.status("agents/x"))
                .contains(new KillSwitchStatus("agents/x", "ops-A", "drill", T0));
    }

    @Test
    void statusIsEmptyOnceTheSwitchIsLifted() {
        store.activate("agents/x", "ops-A", "drill");
        store.requestDeactivate("agents/x", "ops-B", "drill cleanup");
        store.confirmDeactivate("agents/x", "ops-C");

        assertThat(store.status("agents/x")).isEmpty();
    }

    @Test
    void reactivationRecordsTheNewOperatorReasonAndTime() {
        SettableClock clock = new SettableClock(T0);
        InMemoryKillSwitchStore timed = new InMemoryKillSwitchStore(clock);
        timed.activate("agents/x", "ops-A", "drill");
        timed.requestDeactivate("agents/x", "ops-B", "cleanup");
        timed.confirmDeactivate("agents/x", "ops-C");
        clock.set(T0.plusSeconds(3600));
        timed.activate("agents/x", "ops-D", "real incident");

        assertThat(timed.status("agents/x"))
                .contains(new KillSwitchStatus("agents/x", "ops-D", "real incident", T0.plusSeconds(3600)));
    }
}
