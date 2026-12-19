package group.esploro.regulus.cli.cmd.policy;

import group.esploro.regulus.policy.language.PolicyEvaluation;
import group.esploro.regulus.policy.language.PolicyEvaluator;
import group.esploro.regulus.policy.language.PolicyParseException;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.language.PolicySets;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * {@code regulus policy test <rules> <fixtures>}.
 *
 * <p>Loads one policy file (or every {@code *.yaml}/{@code *.yml} policy file under a
 * directory, merged in path order) and evaluates it against fixture cases. Each fixture names
 * an input (tenant, jurisdiction, purpose code, target, identity claims, request attributes)
 * and the expected outcome (effect, and optionally rule id, code and clause).
 *
 * <p>Prints one {@code PASS} or {@code FAIL} line per fixture, then a summary. Exit codes:
 * {@code 0} = every fixture passed; {@code 1} = at least one fixture failed; {@code 2} = a
 * rule or fixture file could not be read or validated.
 */
@Command(
        name = "test",
        description = "Evaluate policy rules against fixture cases and report pass or fail per fixture.",
        mixinStandardHelpOptions = true)
public final class PolicyTestCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Parameters(index = "0", paramLabel = "RULES",
            description = "Policy YAML file, or directory of policy files to merge in path order.")
    Path rulesPath;

    @Parameters(index = "1", paramLabel = "FIXTURES",
            description = "Fixture YAML file, or directory of fixture files.")
    Path fixturesPath;

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();

        PolicySet policy;
        List<PolicyFixtures.Fixture> fixtures;
        try {
            policy = PolicySets.merge(PolicySets.parseAll(rulesPath));
            fixtures = PolicyFixtures.load(fixturesPath);
        } catch (PolicyParseException e) {
            err.println("regulus policy test: " + e.getMessage());
            return 2;
        }

        int passed = 0;
        int failed = 0;
        for (PolicyFixtures.Fixture fixture : fixtures) {
            PolicyEvaluation evaluation = PolicyEvaluator.evaluate(policy, fixture.input());
            List<String> mismatches = fixture.mismatches(evaluation);
            if (mismatches.isEmpty()) {
                passed++;
                out.println("PASS  " + fixture.label());
                continue;
            }
            failed++;
            out.println("FAIL  " + fixture.label() + " — " + String.join("; ", mismatches));
        }
        out.println("regulus policy test: " + passed + " passed, " + failed + " failed");
        return failed == 0 ? 0 : 1;
    }
}
