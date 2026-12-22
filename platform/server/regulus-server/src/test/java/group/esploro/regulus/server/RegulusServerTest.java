package group.esploro.regulus.server;

import group.esploro.regulus.adk.plugins.FileKillSwitchStore;
import group.esploro.regulus.adk.plugins.InMemoryKillSwitchStore;
import group.esploro.regulus.adk.plugins.ModelRegistry;
import group.esploro.regulus.adk.plugins.RegulusKillSwitchPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin.Tier;
import group.esploro.regulus.server.RegulusServer.Serve;
import group.esploro.regulus.server.RegulusServer.Serve.LoadedModel;
import group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegulusServerTest {

    @Test
    void inventoryModelWithoutModelTierIsRegisteredAsExperimental(@TempDir Path tempDir) throws IOException {
        Path file = writeInventory(tempDir, "credit_default_v1.json", "credit_default_v1");

        List<LoadedModel> loaded = Serve.loadInventories(List.of(file), Map.of());
        ModelRegistry registry = Serve.registry(Map.of(), loaded);

        assertThat(loaded).hasSize(1);
        assertThat(loaded.get(0).modelId()).isEqualTo("credit_default_v1");
        assertThat(loaded.get(0).tier()).isEqualTo(Tier.EXPERIMENTAL);
        assertThat(loaded.get(0).missingFields()).containsExactly(
                "intended_use", "accountable_owner", "approver", "risk_tier", "autonomy", "human_involvement");
        assertThat(registry.isRegistered("credit_default_v1")).isTrue();
        assertThat(registry.tierOf("credit_default_v1")).isEqualTo(Tier.EXPERIMENTAL);
        assertThat(registry.isRegistered("gemini-2.5-pro")).isTrue();
        assertThat(registry.tierOf("gemini-2.5-pro")).isEqualTo(Tier.REGULATED);
        assertThat(registry.isRegistered("unlisted-model")).isFalse();
        assertThat(Serve.formatInventoryLine(loaded.get(0)))
                .contains("credit_default_v1", "EXPERIMENTAL", "intended_use");
    }

    @Test
    void inventoryModelUsesTierFromModelTierFlag(@TempDir Path tempDir) throws IOException {
        Path first = writeInventory(tempDir, "credit_default_v1.json", "credit_default_v1");
        Path second = writeInventory(tempDir, "fraud_score_v2.json", "fraud_score_v2");

        Serve serve = new Serve();
        new CommandLine(serve).parseArgs(
                "--profiles", "uk-gdpr",
                "--model-inventory", first.toString(),
                "--model-inventory", second.toString(),
                "--model-tier", "credit_default_v1=REGULATED");

        List<LoadedModel> loaded = Serve.loadInventories(serve.modelInventories, serve.modelTiers);
        ModelRegistry registry = Serve.registry(serve.modelTiers, loaded);

        assertThat(registry.isRegistered("credit_default_v1")).isTrue();
        assertThat(registry.tierOf("credit_default_v1")).isEqualTo(Tier.REGULATED);
        assertThat(registry.isRegistered("fraud_score_v2")).isTrue();
        assertThat(registry.tierOf("fraud_score_v2")).isEqualTo(Tier.EXPERIMENTAL);
    }
    @Test
    void auditAllowsFlagIsPassedToPlugins() {
        Serve serve = new Serve();

        new CommandLine(serve).parseArgs("--profiles", "uk-gdpr", "--audit-allows");

        ComplianceProfile profile = ComplianceProfiles.compose(serve.profiles);
        RegulusDataResidencyPlugin residency =
                RegulusDataResidencyPlugin.fromPolicy(profile.residency());

        RegulusPlugins plugins = serve.buildPlugins(profile, residency, List.of(), null);

        assertThat(plugins.auditAllows()).isTrue();
    }
    @Test
    void brokenInventoryFileStopsStartupWithFileName(@TempDir Path tempDir) throws IOException {
        Path broken = tempDir.resolve("broken-inventory.json");
        Files.writeString(broken, "{not json");
        StringWriter err = new StringWriter();

        int exit = new CommandLine(new RegulusServer())
                .setErr(new PrintWriter(err))
                .execute("serve", "--profiles", "uk-gdpr", "--model-inventory", broken.toString());

        assertThat(exit).isNotZero();
        assertThat(err.toString()).contains("broken-inventory.json");

        Path missingId = tempDir.resolve("missing-id.json");
        Files.writeString(missingId, """
                {"model_id": null, "task": "binary", "missing": []}
                """);
        assertThatThrownBy(() -> Serve.loadInventories(List.of(missingId), Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing-id.json");
    }

    private static Path writeInventory(Path dir, String fileName, String modelId) throws IOException {
        Path file = dir.resolve(fileName);
        Files.writeString(file, """
                {
                  "model_id": "%s",
                  "technology": "XGBoost",
                  "task": "binary",
                  "source_sha256": "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0",
                  "version_history": [{"autoxgb": "0.2.0"}],
                  "missing": [
                    "intended_use",
                    "accountable_owner",
                    "approver",
                    "risk_tier",
                    "autonomy",
                    "human_involvement"
                  ],
                  "requires_institution_input": [
                    "intended_use",
                    "accountable_owner",
                    "approver",
                    "risk_tier",
                    "autonomy",
                    "human_involvement"
                  ]
                }
                """.formatted(modelId));
        return file;
    }

    @Test
    void killSwitchStoreFlagSelectsTheFileStore(@TempDir Path tempDir) {
        Path file = tempDir.resolve("ks.json");
        Serve serve = new Serve();
        new CommandLine(serve).parseArgs("--profiles", "uk-gdpr", "--kill-switch-store", file.toString());

        RegulusKillSwitchPlugin plugin = Serve.killSwitch(serve.noKillSwitch, serve.killSwitchStore);
        assertThat(plugin.store()).isInstanceOf(FileKillSwitchStore.class);
        assertThat(plugin.isDualControl()).isTrue();
        assertThat(Serve.describeKillSwitch(plugin)).isEqualTo("file " + file.toAbsolutePath());
        assertThat(file).exists();
    }

    @Test
    void withoutAStoreTheKillSwitchIsInMemoryAndSaysSo() {
        RegulusKillSwitchPlugin plugin = Serve.killSwitch(false, null);
        assertThat(plugin.store()).isInstanceOf(InMemoryKillSwitchStore.class);
        assertThat(Serve.describeKillSwitch(plugin)).isEqualTo("in-memory");
        assertThat(Serve.IN_MEMORY_WARNING).contains("--kill-switch-store");
        assertThat(Serve.killSwitch(true, null)).isNull();
        assertThat(Serve.describeKillSwitch(null)).isEqualTo("off");
    }

    @Test
    void noKillSwitchAndAStoreCannotBeCombined(@TempDir Path tempDir) {
        assertThatThrownBy(() -> Serve.killSwitch(true, tempDir.resolve("ks.json")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be used together");
    }

    @Test
    void unreadableKillSwitchStoreStopsStartup(@TempDir Path tempDir) throws IOException {
        Path broken = tempDir.resolve("broken-ks.json");
        Files.writeString(broken, "{\"version\":1,\"scopes\":");
        assertThatThrownBy(() -> Serve.killSwitch(false, broken)).isInstanceOf(UncheckedIOException.class);

        StringWriter err = new StringWriter();
        int exit = new CommandLine(new RegulusServer())
                .setErr(new PrintWriter(err))
                .execute("serve", "--profiles", "uk-gdpr", "--port", "0", "--audit-stdout",
                        "--kill-switch-store", broken.toString());

        assertThat(exit).isEqualTo(2);
        assertThat(err.toString()).contains("broken-ks.json", "Cannot read kill-switch store");
    }
}
