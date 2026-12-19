package group.esploro.regulus.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegulusPolicyCompileTaskTest {

    private static final String VALID_POLICY = """
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: acme-policy
              version: "1"
            spec:
              rules:
                - id: block-non-uk-credit
                  clause: "UK GDPR Art. 5(1)(b)"
                  when:
                    tenant: acme-uk
                  then:
                    effect: block
                    code: outside_credit_policy
                    reason: Credit decisions are restricted to UK tenants.
            """;

    private static final String INVALID_POLICY = """
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: broken
              version: "1"
            spec:
              rules:
                - id: typo
                  when:
                    purpos: CREDIT_DECISION
                  then:
                    effect: block
                    code: x
                    reason: y
            """;

    @Test
    void doesNothingWhenNoPolicySourceIsDeclared() {
        assertThatNoException().isThrownBy(() -> newTask(List.of()).compile());
    }

    @Test
    void acceptsEveryYamlFileUnderADirectory(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("valid.yaml"), VALID_POLICY);

        assertThatNoException().isThrownBy(() -> newTask(List.of(dir.toString())).compile());
    }

    @Test
    void failsNamingTheFileAndTheProblem(@TempDir Path dir) throws Exception {
        Path broken = dir.resolve("broken.yaml");
        Files.writeString(broken, INVALID_POLICY);

        assertThatThrownBy(() -> newTask(List.of(dir.toString())).compile())
                .isInstanceOf(GradleException.class)
                .hasMessageContaining("regulusPolicyCompile:")
                .hasMessageContaining("broken.yaml")
                .hasMessageContaining("unknown key 'purpos'");
    }

    @Test
    void failsWhenAConfiguredPathIsMissing(@TempDir Path dir) {
        assertThatThrownBy(() -> newTask(List.of(dir.resolve("absent").toString())).compile())
                .isInstanceOf(GradleException.class)
                .hasMessageContaining("does not exist");
    }

    @Test
    void failsWhenADirectoryContainsNoPolicyFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("notes.txt"), "not a policy");

        assertThatThrownBy(() -> newTask(List.of(dir.toString())).compile())
                .isInstanceOf(GradleException.class)
                .hasMessageContaining("no policy files");
    }

    private static RegulusPolicyCompileTask newTask(List<String> policySources) {
        Project project = ProjectBuilder.builder().build();
        project.getPlugins().apply("group.esploro.compliance");
        project.getExtensions().getByType(RegulusComplianceExtension.class)
                .setPolicySources(policySources);
        return project.getTasks()
                .named("regulusPolicyCompile", RegulusPolicyCompileTask.class)
                .get();
    }
}
