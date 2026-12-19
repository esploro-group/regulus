package group.esploro.regulus.cli.cmd.policy;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

import java.util.concurrent.Callable;

/**
 * {@code regulus policy ...} subcommand group: offline tools for policy rules written in
 * the Regulus policy language.
 */
@Command(
        name = "policy",
        description = "Policy-language tools: test rules against fixture cases offline.",
        mixinStandardHelpOptions = true,
        subcommands = {
                PolicyTestCommand.class
        })
public final class PolicyCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getOut());
        return 0;
    }
}
