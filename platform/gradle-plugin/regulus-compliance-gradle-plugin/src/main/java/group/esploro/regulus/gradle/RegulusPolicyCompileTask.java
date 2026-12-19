package group.esploro.regulus.gradle;

import group.esploro.regulus.policy.language.PolicyParseException;
import group.esploro.regulus.policy.language.PolicySet;
import group.esploro.regulus.policy.language.PolicySets;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.TaskAction;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Validates every policy source declared in {@code regulusCompliance.policySources}.
 *
 * <p>A source is either one policy file or a directory of policy files
 * ({@code *.yaml}/{@code *.yml}, recursive). Each file must parse under the Regulus policy
 * language, so a typo, an unknown key or a duplicate rule id fails the build instead of
 * silently changing a runtime decision. The task is a no-op when no source is declared and
 * fails naming the file and the problem when a source is missing or invalid.
 */
public abstract class RegulusPolicyCompileTask extends DefaultTask {

    @TaskAction
    public void compile() {
        List<String> sources = policySources();
        if (sources.isEmpty()) {
            getLogger().lifecycle("regulusPolicyCompile: no policy sources declared, nothing to validate");
            return;
        }
        sources.forEach(this::validate);
    }

    private List<String> policySources() {
        RegulusComplianceExtension extension = getProject().getExtensions()
                .getByType(RegulusComplianceExtension.class);
        List<String> sources = extension.getPolicySources();
        return sources == null ? List.of() : sources.stream().filter(Objects::nonNull).toList();
    }

    private void validate(String source) {
        Path path = getProject().file(source).toPath();
        try {
            List<PolicySet> sets = PolicySets.parseAll(path);
            getLogger().lifecycle("regulusPolicyCompile: validated {} policy set(s) in {}",
                    sets.size(), source);
        } catch (PolicyParseException e) {
            throw new GradleException("regulusPolicyCompile: " + e.getMessage(), e);
        }
    }
}
