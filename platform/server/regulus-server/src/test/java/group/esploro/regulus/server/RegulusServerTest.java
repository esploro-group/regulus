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
import group.esploro.regulus.policy.language.PolicyParseException;
import group.esploro.regulus.policy.language.PolicyRule;
import group.esploro.regulus.server.RegulusServer.Serve.LoadedPolicies;
import group.esploro.regulus.server.RegulusServer.Serve.PolicyFile;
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
    private static Path writePolicy(Path dir, String fileName, String setId, String ruleId) throws IOException {
        Path file = dir.resolve(fileName);
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: %s
                  version: "1"
                spec:
                  rules:
                    - id: %s
                      clause: "Internal policy"
                      when:
                        target:
                          kind: tool
                          id: wire_transfer
                      then:
                        effect: block
                        code: blocked
                        reason: Not allowed
                """.formatted(setId, ruleId));
        return file;
    }

    @Test
    void withoutPolicyFlagNothingIsLoaded() {
        Serve serve = new Serve();
        new CommandLine(serve).parseArgs("--profiles", "uk-gdpr");

        assertThat(Serve.loadPolicies(serve.policyPaths)).isNull();
    }

    @Test
    void policyPathsLoadInFlagOrderAndDirectoriesInPathOrder(@TempDir Path tempDir) throws IOException {
        Path single = writePolicy(tempDir, "single.yaml", "single", "rule-single");
        Path dir = tempDir.resolve("rules");
        Path b = writePolicy(dir, "b.yml", "set-b", "rule-b");
        Path a = writePolicy(dir, "a.yaml", "set-a", "rule-a");
        Path nested = writePolicy(dir, "nested/c.yaml", "set-c", "rule-c");
        Files.writeString(dir.resolve("README.md"), "not a policy");

        Serve serve = new Serve();
        new CommandLine(serve).parseArgs("--profiles", "uk-gdpr",
                "--policy", single.toString(), "--policy", dir.toString());
        LoadedPolicies loaded = Serve.loadPolicies(serve.policyPaths);

        assertThat(loaded.files()).extracting(PolicyFile::file).containsExactly(single, a, b, nested);
        assertThat(loaded.policySet().rules()).extracting(PolicyRule::id)
                .containsExactly("rule-single", "rule-a", "rule-b", "rule-c");
        assertThat(loaded.files().get(0).sha256()).isEqualTo(Serve.sha256(single)).hasSize(64);
        assertThat(loaded.digest()).hasSize(64)
                .isNotEqualTo(Serve.loadPolicies(List.of(dir, single)).digest())
                .isEqualTo(Serve.loadPolicies(serve.policyPaths).digest());
        assertThat(Serve.formatPolicyLine(loaded.files().get(0)))
                .isEqualTo("policy: " + single.toAbsolutePath() + " sha256=" + Serve.sha256(single));

        ComplianceProfile profile = ComplianceProfiles.compose(serve.profiles);
        assertThat(Serve.combine(loaded.policySet(), profile).rules()).extracting(PolicyRule::id)
                .startsWith("rule-single", "rule-a", "rule-b", "rule-c")
                .contains("builtin-purpose-binding");
    }

    @Test
    void invalidPolicyFileStopsStartupWithTheParseError(@TempDir Path tempDir) throws IOException {
        Path broken = tempDir.resolve("broken-policy.yaml");
        Files.writeString(broken, """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: broken
                  version: "1"
                  colour: red
                spec:
                  rules: []
                """);
        StringWriter err = new StringWriter();

        int exit = new CommandLine(new RegulusServer())
                .setErr(new PrintWriter(err))
                .execute("serve", "--profiles", "uk-gdpr", "--port", "0", "--audit-stdout",
                        "--policy", broken.toString());

        assertThat(exit).isEqualTo(2);
        assertThat(err.toString()).contains("regulus-server: invalid policy:", "broken-policy.yaml", "colour");
    }

    @Test
    void duplicateRuleIdsAcrossPolicyFilesStopStartup(@TempDir Path tempDir) throws IOException {
        Path first = writePolicy(tempDir, "first.yaml", "first", "same-rule");
        Path second = writePolicy(tempDir.resolve("more"), "second.yaml", "second", "same-rule");
        assertThatThrownBy(() -> Serve.loadPolicies(List.of(first, second)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("same-rule");

        Path clash = writePolicy(tempDir.resolve("clash"), "clash.yaml", "clash", "builtin-purpose-binding");
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new RegulusServer())
                .setErr(new PrintWriter(err))
                .execute("serve", "--profiles", "uk-gdpr", "--port", "0", "--audit-stdout",
                        "--policy", clash.toString());
        assertThat(exit).isEqualTo(2);
        assertThat(err.toString()).contains("invalid policy:", "builtin-purpose-binding");
    }

    @Test
    void missingPolicyPathStopsStartup(@TempDir Path tempDir) {
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new RegulusServer())
                .setErr(new PrintWriter(err))
                .execute("serve", "--profiles", "uk-gdpr", "--port", "0", "--audit-stdout",
                        "--policy", tempDir.resolve("nope.yaml").toString());
        assertThat(exit).isEqualTo(2);
        assertThat(err.toString()).contains("invalid policy:", "nope.yaml", "does not exist");
    }
}
