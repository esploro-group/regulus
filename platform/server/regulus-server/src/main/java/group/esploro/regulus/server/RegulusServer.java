package group.esploro.regulus.server;

import group.esploro.regulus.adk.plugins.AuditSink;
import group.esploro.regulus.adk.plugins.FileKillSwitchStore;
import group.esploro.regulus.adk.plugins.ModelRegistry;
import group.esploro.regulus.adk.plugins.PolicyDecider;
import group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin;
import group.esploro.regulus.adk.plugins.RegulusKillSwitchPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin.Tier;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.adk.plugins.RegulusPolicyPlugin;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.compliance.ControlBinding;
import group.esploro.regulus.compliance.ResidencyPolicy;
import group.esploro.regulus.policy.language.PolicyParseException;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.language.PolicySets;
import group.esploro.regulus.policy.language.ShippedPolicies;
import group.esploro.regulus.registry.AutoxgbInventoryReader;
import group.esploro.regulus.registry.ModelRegistryEntry;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

/**
 * {@code regulus-server}: runs the Regulus controls as a local HTTP control plane so ADK agents in
 * Python, Go or TypeScript get the same decisions and the same audit chain as Java agents.
 *
 * <pre>
 * java -jar regulus-server.jar serve --profiles uk-gdpr,fca-sysc --audit-file audit.jsonl
 * </pre>
 */
@Command(name = "regulus-server", mixinStandardHelpOptions = true,
        versionProvider = RegulusServer.Version.class,
        description = "The Regulus control plane for ADK agents in any language.",
        subcommands = RegulusServer.Serve.class)
public final class RegulusServer {

    public static void main(String[] args) {
        System.exit(new CommandLine(new RegulusServer()).execute(args));
    }

    static String version() {
        String v = RegulusServer.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    static final class Version implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"regulus-server " + version()};
        }
    }

    @Command(name = "serve", mixinStandardHelpOptions = true,
            description = "Serve the Regulus controls over HTTP (see /v1/openapi.yaml).")
    static final class Serve implements Callable<Integer> {

        @Spec
        CommandLine.Model.CommandSpec spec;

        @Option(names = "--host", defaultValue = "127.0.0.1",
                description = "Address to bind (default: ${DEFAULT-VALUE}; loopback only).")
        String host;

        @Option(names = "--port", defaultValue = "8787", description = "Port (default: ${DEFAULT-VALUE}).")
        int port;

        @Option(names = "--profiles", required = true, split = ",",
                description = "Compliance profiles to compose, e.g. uk-gdpr,fca-sysc.")
        List<String> profiles;

        @Option(names = "--token", defaultValue = "${env:REGULUS_SERVER_TOKEN}",
                description = "Bearer token required on every request (default: $REGULUS_SERVER_TOKEN). "
                        + "Without one, the kill switch cannot be changed over HTTP.")
        String token;

        @Option(names = "--audit-file", defaultValue = "regulus-audit.jsonl",
                description = "JSON-lines audit chain, checked by `regulus audit verify` (default: ${DEFAULT-VALUE}).")
        Path auditFile;

        @Option(names = "--audit-stdout", description = "Print audit events to stdout instead of a file.")
        boolean auditStdout;

        @Option(names = "--audit-allows", description = "Record successful control checks as ALLOWED audit events.")
        boolean auditAllows;

        @Option(names = "--allowed-regions", split = ",",
                description = "Residency allowlist (default: the profiles' allowlist).")
        List<String> allowedRegions;

        @Option(names = "--deployment-region",
                description = "Region used when a call names none; must be in the allowlist.")
        String deploymentRegion;

        @Option(names = "--tenant-tier", defaultValue = "STANDARD",
                description = "Model-risk ceiling: ${COMPLETION-CANDIDATES} (default: ${DEFAULT-VALUE}).")
        Tier tenantTier;

        @Option(names = "--model-tier", split = ",",
                description = "Extra model registry entries, e.g. my-model=REGULATED. Added to the default registry.")
        Map<String, Tier> modelTiers = new LinkedHashMap<>();

        @Option(names = "--model-inventory", paramLabel = "<file>",
                description = "AutoXGBoost inventory JSON record to register (repeatable). "
                        + "Tier comes from --model-tier, defaulting to EXPERIMENTAL.")
        List<Path> modelInventories = new ArrayList<>();

        @Option(names = "--policy", paramLabel = "<file|dir>",
                description = "Policy YAML file, or directory of *.yaml/*.yml policy files loaded in path order "
                        + "(repeatable). Its rules are tried before the profiles' built-in rules; the first match "
                        + "decides. An invalid file stops start-up.")
        List<Path> policyPaths = new ArrayList<>();

        @Option(names = "--no-kill-switch", description = "Run without the kill switch.")
        boolean noKillSwitch;

        @Option(names = "--kill-switch-store", paramLabel = "<file>",
                description = "JSON file that keeps kill-switch state across restarts. An active switch, and a "
                        + "pending deactivation request, are reloaded on start. Without it the state is in memory "
                        + "and a restart clears every switch.")
        Path killSwitchStore;

        RegulusPlugins buildPlugins(
                ComplianceProfile profile,
                RegulusDataResidencyPlugin residencyPlugin,
                List<LoadedModel> inventory,
                RegulusKillSwitchPlugin killSwitch) {
            return buildPlugins(profile, residencyPlugin, inventory, killSwitch, null);
        }

        RegulusPlugins buildPlugins(
                ComplianceProfile profile,
                RegulusDataResidencyPlugin residencyPlugin,
                List<LoadedModel> inventory,
                RegulusKillSwitchPlugin killSwitch,
                LoadedPolicies policies) {

        RegulusPlugins.Builder b = RegulusPlugins.builder(profile)
                .auditSink(auditStdout ? AuditSink.stdout() : AuditSink.jsonl(auditFile))
                .residency(residencyPlugin)
                .auditAllows(auditAllows)
                .modelRisk(RegulusModelRiskPlugin.tier(tenantTier, registry(modelTiers, inventory)));

        if (policies != null) {
            b.policyDigest(policies.digest());
            b.policy(RegulusPolicyPlugin.withDecider(profile,
                    PolicyDecider.fromPolicySet(combine(policies.policySet(), profile))));
        }
        b.killSwitch(killSwitch);
        return b.build();
        }

        @Override
        public Integer call() throws Exception {
            List<LoadedModel> inventory;
            RegulusKillSwitchPlugin killSwitch;
            LoadedPolicies policies;
            ComplianceProfile profile = ComplianceProfiles.compose(profiles);
            try {
                inventory = loadInventories(modelInventories, modelTiers);
                policies = loadPolicies(policyPaths);
                if (policies != null) combine(policies.policySet(), profile);
                killSwitch = killSwitch(noKillSwitch, killSwitchStore);
            } catch (PolicyParseException e) {
                return fail("invalid policy: " + e.getMessage());
            } catch (IllegalArgumentException | UncheckedIOException e) {
                return fail(e.getMessage());
            }

            ResidencyPolicy residency = allowedRegions == null || allowedRegions.isEmpty()
                    ? profile.residency()
                    : new ResidencyPolicy(Set.copyOf(allowedRegions), profile.residency().requireCmek(),
                            profile.residency().crossBorderTransfer());
            RegulusDataResidencyPlugin residencyPlugin = RegulusDataResidencyPlugin.fromPolicy(residency);
            if (deploymentRegion != null) residencyPlugin = residencyPlugin.withDeploymentRegion(deploymentRegion);

            RegulusPlugins plugins = buildPlugins(profile, residencyPlugin, inventory, killSwitch, policies);

            ControlPlaneHttpServer server = new ControlPlaneHttpServer(
                    plugins.controlPlane(), host, port, token, version());
            server.start();
            for (LoadedModel model : inventory) {
                System.err.println(formatInventoryLine(model));
            }
            if (policies != null) {
                for (PolicyFile file : policies.files()) {
                    System.err.println(formatPolicyLine(file));
                }
                System.err.println("policy-digest: " + policies.digest());
            }
            System.err.printf("regulus-server %s listening on http://%s:%d (profile %s; audit %s; token %s; "
                            + "kill switch %s)%n",
                    version(), host, server.port(), profile.id(),
                    auditStdout ? "stdout" : auditFile.toAbsolutePath(), token == null || token.isBlank() ? "off" : "on",
                    describeKillSwitch(killSwitch));
            if (killSwitch != null && !(killSwitch.store() instanceof FileKillSwitchStore)) {
                System.err.println(IN_MEMORY_WARNING);
            }
            CountDownLatch stop = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                stop.countDown();
            }));
            stop.await();
            return 0;
        }

        private int fail(String message) {
            PrintWriter err = spec != null ? spec.commandLine().getErr() : new PrintWriter(System.err, true);
            err.println("regulus-server: " + message);
            err.flush();
            return 2;
        }

        record PolicyFile(Path file, String sha256) {}

        record LoadedPolicies(PolicySet policySet, List<PolicyFile> files) {

            /**
             * One digest for everything loaded: the SHA-256 of each file's SHA-256 in hex, one per
             * line, in load order. Recorded as {@code details.policy_digest} on audited decisions.
             */
            String digest() {
                StringBuilder lines = new StringBuilder();
                for (PolicyFile file : files) {
                    lines.append(file.sha256()).append('\n');
                }
                try {
                    byte[] hash = MessageDigest.getInstance("SHA-256")
                            .digest(lines.toString().getBytes(StandardCharsets.UTF_8));
                    return HexFormat.of().formatHex(hash);
                } catch (NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        /**
         * Loads every {@code --policy} path in the order given, each with the same loader as
         * {@code regulus policy test}: a file on its own, or every {@code *.yaml}/{@code *.yml}
         * file under a directory in path order.
         *
         * @return the merged rules and the files they came from, or {@code null} with no paths
         * @throws PolicyParseException if a path is missing, a file is invalid or two files
         *         define the same rule id
         */
        static LoadedPolicies loadPolicies(List<Path> paths) {
            if (paths == null || paths.isEmpty()) return null;
            List<PolicySet> sets = new ArrayList<>();
            List<PolicyFile> files = new ArrayList<>();
            for (Path path : paths) {
                sets.addAll(PolicySets.parseAll(path));
                for (Path file : policyFiles(path)) {
                    files.add(new PolicyFile(file, sha256(file)));
                }
            }
            return new LoadedPolicies(PolicySets.merge(sets), List.copyOf(files));
        }

        /** The custom rules first, then the shipped rules bound to {@code profile}'s controls. */
        static PolicySet combine(PolicySet custom, ComplianceProfile profile) {
            Map<String, String> clauses = new LinkedHashMap<>();
            for (ControlBinding binding : profile.controls()) {
                clauses.putIfAbsent(binding.mechanism(), binding.clause());
            }
            return PolicySets.merge(List.of(custom, ShippedPolicies.bind(clauses, profile.displayName())));
        }

        static String formatPolicyLine(PolicyFile file) {
            return "policy: " + file.file().toAbsolutePath() + " sha256=" + file.sha256();
        }

        private static List<Path> policyFiles(Path path) {
            if (Files.isRegularFile(path)) return List.of(path);
            try (Stream<Path> walk = Files.walk(path)) {
                return walk.filter(Files::isRegularFile)
                        .filter(f -> {
                            String name = f.getFileName().toString().toLowerCase(Locale.ROOT);
                            return name.endsWith(".yaml") || name.endsWith(".yml");
                        })
                        .sorted()
                        .toList();
            } catch (IOException e) {
                throw new PolicyParseException(path + ": cannot list directory: " + e.getMessage(), e);
            }
        }

        static String sha256(Path file) {
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
                return HexFormat.of().formatHex(hash);
            } catch (IOException e) {
                throw new PolicyParseException(file + ": cannot read file: " + e.getMessage(), e);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        static final String IN_MEMORY_WARNING = "regulus-server: warning: kill-switch state is in memory only; "
                + "a restart clears an active switch. Use --kill-switch-store <file> to keep it.";

        /**
         * The kill switch to run with: none, a file-backed one, or the in-memory default.
         *
         * @throws IllegalArgumentException if both {@code --no-kill-switch} and a store are given
         * @throws UncheckedIOException if the store file cannot be read or created; the server must
         *         not start with every switch off in that case
         */
        static RegulusKillSwitchPlugin killSwitch(boolean disabled, Path storeFile) {
            if (disabled) {
                if (storeFile != null) {
                    throw new IllegalArgumentException("--no-kill-switch and --kill-switch-store cannot be used together");
                }
                return null;
            }
            if (storeFile == null) return RegulusKillSwitchPlugin.dualControl();
            return RegulusKillSwitchPlugin.withStore(FileKillSwitchStore.open(storeFile));
        }

        static String describeKillSwitch(RegulusKillSwitchPlugin killSwitch) {
            if (killSwitch == null) return "off";
            if (killSwitch.store() instanceof FileKillSwitchStore f) return "file " + f.file();
            return "in-memory";
        }

        record LoadedModel(String modelId, Tier tier, List<String> missingFields) {}

        static List<LoadedModel> loadInventories(List<Path> files, Map<String, Tier> modelTiers) {
            if (files == null || files.isEmpty()) return List.of();
            AutoxgbInventoryReader reader = new AutoxgbInventoryReader();
            List<LoadedModel> loaded = new ArrayList<>(files.size());
            for (Path file : files) {
                ModelRegistryEntry entry;
                try {
                    entry = reader.read(file);
                } catch (Exception e) {
                    throw new IllegalArgumentException(
                            "Failed to read model inventory " + file + ": " + e.getMessage(), e);
                }
                if (entry.modelId() == null || entry.modelId().isBlank()) {
                    throw new IllegalArgumentException(
                            "Failed to read model inventory " + file + ": model_id is missing or blank");
                }
                Tier tier = modelTiers != null ? modelTiers.getOrDefault(entry.modelId(), Tier.EXPERIMENTAL)
                        : Tier.EXPERIMENTAL;
                loaded.add(new LoadedModel(entry.modelId(), tier, missingFields(entry)));
            }
            return List.copyOf(loaded);
        }

        static String formatInventoryLine(LoadedModel model) {
            return String.format("model-inventory: %s tier=%s requires_institution_input=%s",
                    model.modelId(), model.tier(), model.missingFields());
        }

        private static List<String> missingFields(ModelRegistryEntry entry) {
            Object raw = entry.metadata().get("requires_institution_input");
            if (raw instanceof List<?> list) {
                return list.stream().map(String::valueOf).toList();
            }
            return List.of();
        }

        /** The default registry with {@code extra} layered on top. */
        static ModelRegistry registry(Map<String, Tier> extra) {
            return registry(extra, List.of());
        }

        /** The default registry with inventory models and {@code extra} layered on top. */
        static ModelRegistry registry(Map<String, Tier> extra, List<LoadedModel> inventory) {
            Map<String, Tier> merged = new LinkedHashMap<>();
            if (inventory != null) {
                for (LoadedModel model : inventory) {
                    merged.put(model.modelId(), model.tier());
                }
            }
            if (extra != null) {
                merged.putAll(extra);
            }
            ModelRegistry defaults = ModelRegistry.defaultRegistry();
            if (merged.isEmpty()) return defaults;
            ModelRegistry overrides = ModelRegistry.of(merged);
            return new ModelRegistry() {
                @Override
                public Tier tierOf(String modelId) {
                    return overrides.isRegistered(modelId) ? overrides.tierOf(modelId) : defaults.tierOf(modelId);
                }

                @Override
                public boolean isRegistered(String modelId) {
                    return overrides.isRegistered(modelId) || defaults.isRegistered(modelId);
                }
            };
        }
    }
}
