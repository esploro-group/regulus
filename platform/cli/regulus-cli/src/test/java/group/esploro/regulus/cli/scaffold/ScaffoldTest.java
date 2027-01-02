package group.esploro.regulus.cli.scaffold;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ScaffoldTest {

    @Test
    void producesExpectedFileTree(@TempDir Path tempDir) throws IOException {
        ScaffoldRequest req = new ScaffoldRequest(
                "my-agent",
                tempDir,
                List.of("eu-ai-act", "uk-gdpr"),
                List.of("nist-ai-rmf"),
                "stdout",
                "europe-west2",
                "com.example.agent",
                "0.1.0",
                Scaffold.DEFAULT_ADK_VERSION,
                /* force */ false);

        int rc = new Scaffold().create(req);
        assertThat(rc).isZero();

        Path root = tempDir.resolve("my-agent");
        assertThat(root.resolve("build.gradle.kts")).exists();
        assertThat(root.resolve("settings.gradle.kts")).exists();
        assertThat(root.resolve("gradle.properties")).exists();
        assertThat(root.resolve(".gitignore")).exists();
        assertThat(root.resolve("README.md")).exists();
        assertThat(root.resolve("gradlew")).exists();
        assertThat(root.resolve("gradlew.bat")).exists();
        assertThat(root.resolve("src/main/java/com/example/agent/AgentApplication.java")).exists();
        assertThat(root.resolve("src/main/java/com/example/agent/ChatController.java")).exists();
        assertThat(root.resolve("src/main/resources/application.yaml")).exists();
        assertThat(root.resolve("src/main/resources/logback.xml")).exists();
    }

    @Test
    void buildGradleReferencesResolvedCoords(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(), "stdout",
                "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));

        String build = Files.readString(tempDir.resolve("my-agent/build.gradle.kts"));
        assertThat(build).contains("group.esploro:regulus-ai-bom:0.1.0");
        assertThat(build).contains("com.google.adk:google-adk:" + Scaffold.DEFAULT_ADK_VERSION);
        assertThat(build).contains("group.esploro:regulus-ai-adk-spring-boot-starter");
    }

    @Test
    void applicationYamlContainsProfilesAndFrameworks(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act", "uk-gdpr"),
                List.of("nist-ai-rmf", "iso-42001"),
                "stdout", "europe-west2",
                "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));

        String yaml = Files.readString(tempDir.resolve("my-agent/src/main/resources/application.yaml"));
        assertThat(yaml).contains("[eu-ai-act, uk-gdpr]");
        assertThat(yaml).contains("[nist-ai-rmf, iso-42001]");
        assertThat(yaml).contains("europe-west2");
    }

    @Test
    void agentApplicationHasCorrectPackage(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "stdout", "europe-west2",
                "com.tenant.bank.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));

        Path appFile = tempDir.resolve("my-agent/src/main/java/com/tenant/bank/agent/AgentApplication.java");
        assertThat(appFile).exists();
        String content = Files.readString(appFile);
        assertThat(content).startsWith("package com.tenant.bank.agent;");
    }

    @Test
    void existingDirectoryWithoutForceReturnsTwo(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "stdout", "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));

        int rc = new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "stdout", "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, /* force */ false));

        assertThat(rc).isEqualTo(2);
    }

    @Test
    void grcAdapterStdoutEnabledByDefault(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "stdout", "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));
        String yaml = Files.readString(tempDir.resolve("my-agent/src/main/resources/application.yaml"));
        assertThat(yaml).contains("stdout: true");
    }

    @Test
    void grcAdapterServiceNowYieldsBlock(@TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "servicenow-irm",
                "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));
        String yaml = Files.readString(tempDir.resolve("my-agent/src/main/resources/application.yaml"));
        assertThat(yaml).contains("servicenow-irm:");
        assertThat(yaml).contains("enabled: true");
    }

    @ParameterizedTest
    @CsvSource({
            "stdout,stdout,true",
            "kafka,stdout,false",
            "servicenow-irm,servicenow-irm,",
            "onetrust-ai-gov,onetrust-ai-gov,",
            "metricstream,metricstream,",
            "webhook,webhook,"
    })
    @SuppressWarnings("unchecked")
    void generatedApplicationYamlKeepsGrcAndAdkUnderRegulus(
            String adapter, String grcKey, String scalar, @TempDir Path tempDir) throws IOException {
        new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("uk-gdpr"), List.of(),
                adapter, "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false));
        String text = Files.readString(tempDir.resolve("my-agent/src/main/resources/application.yaml"));

        Map<String, Object> root = new Yaml().load(text);
        assertThat(root).containsKeys("regulus", "server");
        Map<String, Object> regulus = (Map<String, Object>) root.get("regulus");
        Map<String, Object> grc = (Map<String, Object>) regulus.get("grc");
        assertThat(grc).containsKey(grcKey);
        if (scalar != null) {
            assertThat(grc.get(grcKey)).isEqualTo(Boolean.parseBoolean(scalar));
        } else {
            assertThat(((Map<String, Object>) grc.get(grcKey)).get("enabled")).isEqualTo(true);
        }
        Map<String, Object> adk = (Map<String, Object>) regulus.get("adk");
        assertThat(adk.get("name")).isEqualTo("my-agent");
    }

    @Test
    void materialisesCompleteWrapperAndPrintsJdk21OnlyNextSteps(@TempDir Path tempDir) throws IOException {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int rc = new Scaffold().create(new ScaffoldRequest(
                "my-agent", tempDir,
                List.of("eu-ai-act"), List.of(),
                "stdout", "europe-west2", "com.example.agent",
                "0.1.0", Scaffold.DEFAULT_ADK_VERSION, false),
                new PrintWriter(out), new PrintWriter(err));
        assertThat(rc).isZero();

        Path root = tempDir.resolve("my-agent");
        assertThat(root.resolve("gradle/wrapper/gradle-wrapper.jar")).isRegularFile();
        assertThat(root.resolve("gradle/wrapper/gradle-wrapper.jar")).isNotEmptyFile();
        assertThat(root.resolve("gradle/wrapper/gradle-wrapper.properties")).isRegularFile();
        assertThat(Files.readString(root.resolve("gradle/wrapper/gradle-wrapper.properties")))
                .contains("distributionUrl=");
        assertThat(Files.readString(root.resolve("gradlew"))).contains("GradleWrapperMain");
        assertThat(Files.readString(root.resolve("README.md"))).doesNotContain("gradle wrapper");

        String summary = out.toString();
        assertThat(summary).contains("cd my-agent && ./gradlew bootRun");
        assertThat(summary).doesNotContain("gradle wrapper");
    }
}
