package group.esploro.regulus.cli;

import group.esploro.regulus.cli.cmd.DoctorCommand;
import group.esploro.regulus.cli.cmd.InitCommand;
import group.esploro.regulus.cli.cmd.audit.AuditCommand;
import group.esploro.regulus.cli.cmd.policy.PolicyCommand;
import picocli.CommandLine;
import picocli.CommandLine.Command;

import java.util.concurrent.Callable;

/**
 * Regulus CLI — scaffolds compliant ADK agents, sanity-checks projects.
 *
 * <p>Install:
 * <pre>{@code
 * curl -fsSL https://raw.githubusercontent.com/esploro-group/regulus/main/install.sh | sh
 * }</pre>
 *
 * <p>Use:
 * <pre>{@code
 * regulus init my-agent --profiles=eu-ai-act,uk-gdpr,fca-sysc \
 *                       --frameworks=nist-ai-rmf,iso-42001
 * regulus doctor
 * regulus version
 * }</pre>
 */
@Command(
        name = "regulus",
        mixinStandardHelpOptions = true,
        versionProvider = RegulusCli.VersionProvider.class,
        description = "Scaffold compliant ADK agents and check project health.",
        subcommands = {
                InitCommand.class,
                DoctorCommand.class,
                AuditCommand.class,
                PolicyCommand.class
        })
public final class RegulusCli implements Callable<Integer> {

    public static final String VERSION = resolveVersion(RegulusCli.class.getPackage().getImplementationVersion());

    static String resolveVersion(String implementationVersion) {
        return implementationVersion == null ? "dev" : implementationVersion;
    }

    public static final class VersionProvider implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"Regulus CLI " + VERSION};
        }
    }

    @Override
    public Integer call() {
        // No subcommand given — print usage.
        new CommandLine(this).usage(System.out);
        return 0;
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new RegulusCli()).execute(args);
        System.exit(exitCode);
    }
}
