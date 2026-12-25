package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileKillSwitchStoreTest {

    @Test
    void missingFileStartsInactiveAndIsCreated(@TempDir Path dir) {
        Path file = dir.resolve("nested/kill-switch.json");
        FileKillSwitchStore store = FileKillSwitchStore.open(file);
        assertThat(store.isActive("global")).isFalse();
        assertThat(file).exists();
        assertThat(store.file()).isEqualTo(file.toAbsolutePath());
    }

    @Test
    void activeSwitchSurvivesReopen(@TempDir Path dir) {
        Path file = dir.resolve("ks.json");
        FileKillSwitchStore.open(file).activate("desk", "ops-A", "runaway agent");

        FileKillSwitchStore reopened = FileKillSwitchStore.open(file);
        assertThat(reopened.isActive("desk")).isTrue();
        assertThat(reopened.isActive("other")).isFalse();
    }

    @Test
    void reactivationAfterRestartStillNeedsDualControl(@TempDir Path dir) {
        Path file = dir.resolve("ks.json");
        FileKillSwitchStore.open(file).activate("desk", "ops-A", "incident");

        FileKillSwitchStore reopened = FileKillSwitchStore.open(file);
        assertThat(reopened.requestDeactivate("desk", "ops-B", "fixed")).isFalse();
        assertThat(reopened.isActive("desk")).isTrue();
        assertThatThrownBy(() -> reopened.confirmDeactivate("desk", "ops-B"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Confirming operator must differ");
        reopened.confirmDeactivate("desk", "ops-C");
        assertThat(reopened.isActive("desk")).isFalse();

        assertThat(FileKillSwitchStore.open(file).isActive("desk")).isFalse();
    }

    @Test
    void pendingDeactivationSurvivesReopen(@TempDir Path dir) {
        Path file = dir.resolve("ks.json");
        FileKillSwitchStore first = FileKillSwitchStore.open(file);
        first.activate("desk", "ops-A", "incident");
        first.requestDeactivate("desk", "ops-B", "fixed");

        FileKillSwitchStore reopened = FileKillSwitchStore.open(file);
        assertThat(reopened.isActive("desk")).isTrue();
        assertThat(reopened.isDeactivationPending("desk")).isTrue();
        // The requester is remembered, so they still cannot confirm their own request.
        assertThatThrownBy(() -> reopened.confirmDeactivate("desk", "ops-B"))
                .isInstanceOf(IllegalStateException.class);
        reopened.confirmDeactivate("desk", "ops-C");
        assertThat(FileKillSwitchStore.open(file).isActive("desk")).isFalse();
    }

    @Test
    void confirmWithoutPendingRequestThrows(@TempDir Path dir) {
        FileKillSwitchStore store = FileKillSwitchStore.open(dir.resolve("ks.json"));
        store.activate("desk", "ops-A", "drill");
        assertThatThrownBy(() -> store.confirmDeactivate("desk", "ops-B"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No pending deactivation");
        assertThat(store.isActive("desk")).isTrue();
    }

    @Test
    void requestOnInactiveScopeReturnsTrue(@TempDir Path dir) {
        FileKillSwitchStore store = FileKillSwitchStore.open(dir.resolve("ks.json"));
        assertThat(store.requestDeactivate("desk", "ops-B", "noop")).isTrue();
    }

    @Test
    void corruptFileRefusesToOpen(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("ks.json");
        Files.writeString(file, "{not json");
        assertThatThrownBy(() -> FileKillSwitchStore.open(file))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("Cannot read kill-switch store");
        // The broken file is left for an operator to inspect, not overwritten.
        assertThat(Files.readString(file)).isEqualTo("{not json");
    }

    @Test
    void fileWithoutScopesOrWithUnknownVersionRefusesToOpen(@TempDir Path dir) throws IOException {
        Path noScopes = dir.resolve("a.json");
        Files.writeString(noScopes, "{\"version\":1}");
        assertThatThrownBy(() -> FileKillSwitchStore.open(noScopes)).isInstanceOf(UncheckedIOException.class);

        Path future = dir.resolve("b.json");
        Files.writeString(future, "{\"version\":99,\"scopes\":{}}");
        assertThatThrownBy(() -> FileKillSwitchStore.open(future))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("unsupported version");
    }

    @Test
    void pathThatIsADirectoryRefusesToOpen(@TempDir Path dir) {
        assertThatThrownBy(() -> FileKillSwitchStore.open(dir)).isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void writesLeaveNoTemporaryFiles(@TempDir Path dir) throws IOException {
        FileKillSwitchStore store = FileKillSwitchStore.open(dir.resolve("ks.json"));
        store.activate("a", "ops-A", "x");
        store.activate("b", "ops-A", "y");
        store.requestDeactivate("a", "ops-B", "z");
        store.confirmDeactivate("a", "ops-C");
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly("ks.json");
        }
        String json = Files.readString(dir.resolve("ks.json"));
        assertThat(json).contains("\"version\"", "\"b\"").doesNotContain("\"a\"");
    }

    @Test
    void worksAsThePluginStore(@TempDir Path dir) {
        Path file = dir.resolve("ks.json");
        RegulusKillSwitchPlugin plugin = RegulusKillSwitchPlugin.withStore(FileKillSwitchStore.open(file));
        plugin.store().activate("agent:trader", "ops-A", "incident");

        RegulusKillSwitchPlugin restarted = RegulusKillSwitchPlugin.withStore(FileKillSwitchStore.open(file));
        ControlDecision d = restarted.evaluate(CallContext.builder().agentName("trader").build());
        assertThat(d.isAllowed()).isFalse();
    }

    private static final Instant T0 = Instant.parse("2026-12-25T03:00:00Z");

    @Test
    void statusIsEmptyForAScopeThatWasNeverActivated(@TempDir Path dir) {
        assertThat(FileKillSwitchStore.open(dir.resolve("ks.json")).status("desk")).isEmpty();
    }

    @Test
    void statusReportsWhoWhyAndWhenAndSurvivesReopen(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("ks.json");
        FileKillSwitchStore.open(file, new SettableClock(T0)).activate("desk", "ops-A", "runaway agent");

        FileKillSwitchStore reopened = FileKillSwitchStore.open(file);
        assertThat(reopened.status("desk"))
                .contains(new KillSwitchStatus("desk", "ops-A", "runaway agent", T0));
        assertThat(reopened.status("other")).isEmpty();
        assertThat(Files.readString(file)).contains("2026-12-25T03:00:00Z");
    }

    @Test
    void statusKeepsTheActivationDetailsWhileADeactivationIsPending(@TempDir Path dir) {
        Path file = dir.resolve("ks.json");
        SettableClock clock = new SettableClock(T0);
        FileKillSwitchStore first = FileKillSwitchStore.open(file, clock);
        first.activate("desk", "ops-A", "incident");
        clock.set(T0.plusSeconds(60));
        first.requestDeactivate("desk", "ops-B", "fixed");

        assertThat(first.status("desk")).contains(new KillSwitchStatus("desk", "ops-A", "incident", T0));
        assertThat(FileKillSwitchStore.open(file).status("desk"))
                .contains(new KillSwitchStatus("desk", "ops-A", "incident", T0));
    }

    @Test
    void statusIsEmptyOnceTheSwitchIsLifted(@TempDir Path dir) {
        FileKillSwitchStore store = FileKillSwitchStore.open(dir.resolve("ks.json"));
        store.activate("desk", "ops-A", "incident");
        store.requestDeactivate("desk", "ops-B", "fixed");
        store.confirmDeactivate("desk", "ops-C");

        assertThat(store.status("desk")).isEmpty();
    }

    @Test
    void aFileSavedBeforeTimestampsExistedStillOpensAndReportsAnUnknownTime(@TempDir Path dir)
            throws IOException {
        Path file = dir.resolve("ks.json");
        Files.writeString(file, "{\"version\":1,\"scopes\":{\"desk\":{\"active\":true,"
                + "\"activatedBy\":\"ops-A\",\"activationReason\":\"older switch\"}}}");

        FileKillSwitchStore store = FileKillSwitchStore.open(file);

        assertThat(store.isActive("desk")).isTrue();
        assertThat(store.status("desk")).contains(new KillSwitchStatus("desk", "ops-A", "older switch", null));
    }
}
