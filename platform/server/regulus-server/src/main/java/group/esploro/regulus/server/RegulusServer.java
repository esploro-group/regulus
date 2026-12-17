package group.esploro.regulus.server;

import group.esploro.regulus.adk.plugins.AuditSink;
import group.esploro.regulus.adk.plugins.ModelRegistry;
import group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin;
import group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin.Tier;
import group.esploro.regulus.adk.plugins.RegulusPlugins;
import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.compliance.ResidencyPolicy;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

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

        @Option(names = "--no-kill-switch", description = "Run without the kill switch.")
        boolean noKillSwitch;

        @Override
        public Integer call() throws Exception {
            ComplianceProfile profile = ComplianceProfiles.compose(profiles);
            ResidencyPolicy residency = allowedRegions == null || allowedRegions.isEmpty()
                    ? profile.residency()
                    : new ResidencyPolicy(Set.copyOf(allowedRegions), profile.residency().requireCmek(),
                            profile.residency().crossBorderTransfer());
            RegulusDataResidencyPlugin residencyPlugin = RegulusDataResidencyPlugin.fromPolicy(residency);
            if (deploymentRegion != null) residencyPlugin = residencyPlugin.withDeploymentRegion(deploymentRegion);

            RegulusPlugins.Builder b = RegulusPlugins.builder(profile)
                    .auditSink(auditStdout ? AuditSink.stdout() : AuditSink.jsonl(auditFile))
                    .residency(residencyPlugin)
                    .modelRisk(RegulusModelRiskPlugin.tier(tenantTier, registry(modelTiers)));
            if (noKillSwitch) b.killSwitch(null);
            RegulusPlugins plugins = b.build();

            ControlPlaneHttpServer server = new ControlPlaneHttpServer(
                    plugins.controlPlane(), host, port, token, version());
            server.start();
            System.err.printf("regulus-server %s listening on http://%s:%d (profile %s; audit %s; token %s)%n",
                    version(), host, server.port(), profile.id(),
                    auditStdout ? "stdout" : auditFile.toAbsolutePath(), token == null || token.isBlank() ? "off" : "on");
            CountDownLatch stop = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                stop.countDown();
            }));
            stop.await();
            return 0;
        }

        /** The default registry with {@code extra} layered on top. */
        static ModelRegistry registry(Map<String, Tier> extra) {
            ModelRegistry defaults = ModelRegistry.defaultRegistry();
            if (extra == null || extra.isEmpty()) return defaults;
            ModelRegistry overrides = ModelRegistry.of(extra);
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
