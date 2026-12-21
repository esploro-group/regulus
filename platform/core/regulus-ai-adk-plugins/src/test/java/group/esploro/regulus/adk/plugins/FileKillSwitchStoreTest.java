package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
}
