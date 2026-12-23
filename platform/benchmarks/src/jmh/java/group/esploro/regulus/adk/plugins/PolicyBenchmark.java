package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ComplianceProfiles;
import group.esploro.regulus.policy.language.ShippedPolicies;
import group.esploro.regulus.policy.model.PolicyContext;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Shares the engine's package so the benchmark can call its package-private one-shot method. */
@BenchmarkMode(Mode.SampleTime)
@Measurement(time = 1)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Thread)
public class PolicyBenchmark {
    @Param({"1", "5"})
    public int profiles;

    private ComplianceProfile profile;
    private PolicyContext request;

    @Setup
    public void prepare() {
        var ids = List.of("uk-gdpr", "fca-sysc", "pra-ss1-23", "pra-ss2-21", "dora");
        profile = ComplianceProfiles.compose(ids.subList(0, profiles));
        request = PolicyContext.builder()
                .purposeCode("claims-triage")
                .userId("user-1")
                .attribute(PolicyDecider.TARGET_KIND, "model")
                .attribute(PolicyDecider.TARGET_ID, "test-model")
                .build();

        var clauses = new HashMap<String, String>();
        profile.controls().forEach(binding -> clauses.putIfAbsent(binding.mechanism(), binding.clause()));
        var rules = ShippedPolicies.bind(clauses, profile.displayName()).rules();
        var input = PolicyContexts.toInput(request);
        if (clauses.size() != (profiles == 1 ? 7 : 25)
                || rules.size() != (profiles == 1 ? 2 : 3)
                || rules.stream().anyMatch(rule -> rule.when().matches(input))
                || !(evaluate() instanceof PolicyDecision.Allow)) {
            throw new IllegalStateException("Expected distinct bindings and a default allow after all rules");
        }
    }

    @Benchmark
    public PolicyDecision evaluate() {
        return DefaultPolicyEngine.evaluate(profile, request);
    }
}
