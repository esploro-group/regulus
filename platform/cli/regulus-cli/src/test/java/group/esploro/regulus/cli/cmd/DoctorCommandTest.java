package group.esploro.regulus.cli.cmd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DoctorCommandTest {

    @Test
    void emptyDirFailsWithMissingBuildFiles(@TempDir Path tempDir) {
        int exit = new CommandLine(new DoctorCommand())
                .execute("--dir=" + tempDir);
        assertThat(exit).isEqualTo(1);
    }

    @Test
    void wellFormedDirPasses(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("build.gradle.kts"),
                "dependencies {\n" +
                "    implementation(\"com.google.adk:google-adk:1.2.0\")\n" +
                "    implementation(\"group.esploro:regulus-ai-adk-plugins\")\n" +
                "}\n");
        Path appYaml = tempDir.resolve("src/main/resources/application.yaml");
        Files.createDirectories(appYaml.getParent());
        Files.writeString(appYaml,
                "regulus:\n" +
                "  compliance:\n" +
                "    profiles: [eu-ai-act]\n");

        int exit = new CommandLine(new DoctorCommand())
                .execute("--dir=" + tempDir);
        assertThat(exit).isZero();
    }

    @Test
    void aYmlOnlyProjectPasses(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("build.gradle.kts"),
                "dependencies {\n" +
                "    implementation(\"com.google.adk:google-adk:1.2.0\")\n" +
                "    implementation(\"group.esploro:regulus-ai-adk-plugins\")\n" +
                "}\n");
        Path appYml = tempDir.resolve("src/main/resources/application.yml");
        Files.createDirectories(appYml.getParent());
        Files.writeString(appYml,
                "regulus:\n" +
                "  compliance:\n" +
                "    profiles: [eu-ai-act]\n");

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            exit = new CommandLine(new DoctorCommand()).execute("--dir=" + tempDir);
        } finally {
            System.setOut(originalOut);
        }
        assertThat(exit).isZero();
        assertThat(captured.toString(StandardCharsets.UTF_8))
                .contains("✓ application.yml present")
                .doesNotContain("✓ application.yaml present");
    }

    @Test
    void missingBothNamesBothFilesInTheMessage(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("build.gradle.kts"),
                "dependencies {\n" +
                "    implementation(\"com.google.adk:google-adk:1.2.0\")\n" +
                "    implementation(\"group.esploro:regulus-ai-adk-plugins\")\n" +
                "}\n");

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            exit = new CommandLine(new DoctorCommand()).execute("--dir=" + tempDir);
        } finally {
            System.setOut(originalOut);
        }
        assertThat(exit).isEqualTo(1);
        assertThat(captured.toString(StandardCharsets.UTF_8))
                .contains("✗ application.yaml or application.yml missing");
    }

    @Test
    void whenBothExistChecksYamlAndNotesIt(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("build.gradle.kts"),
                "dependencies {\n" +
                "    implementation(\"com.google.adk:google-adk:1.2.0\")\n" +
                "    implementation(\"group.esploro:regulus-ai-adk-plugins\")\n" +
                "}\n");
        Path resources = tempDir.resolve("src/main/resources");
        Files.createDirectories(resources);
        String validYaml = "regulus:\n  compliance:\n    profiles: [eu-ai-act]\n";
        Files.writeString(resources.resolve("application.yaml"), validYaml);
        Files.writeString(resources.resolve("application.yml"), validYaml);

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            exit = new CommandLine(new DoctorCommand()).execute("--dir=" + tempDir);
        } finally {
            System.setOut(originalOut);
        }
        assertThat(exit).isZero();
        assertThat(captured.toString(StandardCharsets.UTF_8))
                .contains("✓ application.yaml present")
                .contains("application.yml is also present");
    }
}
