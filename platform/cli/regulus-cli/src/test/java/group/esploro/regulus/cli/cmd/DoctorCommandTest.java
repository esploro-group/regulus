package group.esploro.regulus.cli.cmd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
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
    void passingProjectPrintsThroughTheCommandLineOut(@TempDir Path tempDir) throws IOException {
        writeWellFormedProject(tempDir);
        StringWriter sw = new StringWriter();

        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(sw, true))
                .execute("--dir=" + tempDir);

        assertThat(exit).isZero();
        assertThat(sw.toString()).contains(
                "✓ build.gradle.kts present",
                "✓ application.yaml present",
                "✓ ADK dependency declared",
                "✓ Regulus BOM / module declared",
                "✓ Regulus YAML root present",
                "✓ compliance section present",
                "✓ profiles declared",
                "regulus doctor: OK");
    }

    @Test
    void failingProjectPrintsMissingChecksThroughTheCommandLineOut(@TempDir Path tempDir) {
        StringWriter sw = new StringWriter();

        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(sw, true))
                .execute("--dir=" + tempDir);

        assertThat(exit).isEqualTo(1);
        assertThat(sw.toString()).contains(
                "✗ build.gradle.kts missing",
                "✗ application.yaml missing");
    }

    @Test
    void applicationYmlIsAcceptedAndNamedInTheOutput(@TempDir Path tempDir) throws IOException {
        writeWellFormedProject(tempDir, "application.yml");
        StringWriter sw = new StringWriter();

        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(sw, true))
                .execute("--dir=" + tempDir);

        assertThat(exit).isZero();
        assertThat(sw.toString())
                .contains("✓ application.yml present", "✓ profiles declared")
                .doesNotContain("missing");
    }

    @Test
    void applicationYamlWinsWhenBothFilesExist(@TempDir Path tempDir) throws IOException {
        writeWellFormedProject(tempDir, "application.yaml");
        Files.writeString(tempDir.resolve("src/main/resources/application.yml"), "unrelated: true\n");
        StringWriter sw = new StringWriter();

        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(sw, true))
                .execute("--dir=" + tempDir);

        assertThat(exit).isZero();
        assertThat(sw.toString()).contains("✓ application.yaml present");
    }

    @Test
        void invalidUtf8BuildFileFailsWithoutStackTrace(@TempDir Path tempDir) throws IOException {
                writeWellFormedProject(tempDir);
                Files.write(tempDir.resolve("build.gradle.kts"), new byte[] {(byte) 0xC3, 0x28});
                StringWriter sw = new StringWriter();

                int exit = new CommandLine(new DoctorCommand())
                        .setOut(new PrintWriter(sw, true))
                        .execute("--dir=" + tempDir);

                assertThat(exit).isEqualTo(1);
                assertThat(sw.toString())
                        .contains("✗ build.gradle.kts is not valid UTF-8", "✓ profiles declared")
                        .doesNotContain("MalformedInputException");
        }

        private static void writeWellFormedProject(Path tempDir) throws IOException {
        writeWellFormedProject(tempDir, "application.yaml");
    }

    private static void writeWellFormedProject(Path tempDir, String yamlName) throws IOException {
        Files.writeString(tempDir.resolve("build.gradle.kts"),
                "dependencies {\n" +
                "    implementation(\"com.google.adk:google-adk:1.2.0\")\n" +
                "    implementation(\"group.esploro:regulus-ai-adk-plugins\")\n" +
                "}\n");
        Path appYaml = tempDir.resolve("src/main/resources").resolve(yamlName);
        Files.createDirectories(appYaml.getParent());
        Files.writeString(appYaml,
                "regulus:\n" +
                "  compliance:\n" +
                "    profiles: [eu-ai-act]\n");
    }
}
