package group.esploro.regulus.cli.cmd;

import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Sanity-checks a Regulus + ADK project. Useful for users not yet running
 * via Gradle — they can run {@code regulus doctor} against any directory
 * to get a quick diagnosis.
 *
 * <p>The Gradle equivalent is {@code ./gradlew regulusAdkDoctor}; this
 * command is the lighter standalone variant.
 */
@Command(
        name = "doctor",
        description = "Check a project for common Regulus / ADK configuration issues.",
        mixinStandardHelpOptions = true)
public final class DoctorCommand implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    @Option(names = "--dir", description = "Project directory to inspect (default: cwd).")
    private Path projectDir = Path.of(".");

    @Override
    public Integer call() throws Exception {
        PrintWriter out = spec.commandLine().getOut();
        boolean ok = true;

        Path buildFile = projectDir.resolve("build.gradle.kts");
        Path appYaml = findApplicationYaml(projectDir.resolve("src/main/resources"));

        ok &= check(buildFile, "build.gradle.kts", out);
        ok &= check(appYaml, appYaml.getFileName().toString(), out);

        if (Files.exists(buildFile)) {
            String build = readUtf8(buildFile, out);
            ok &= contains(build, "com.google.adk:google-adk", "ADK dependency declared", out);
            ok &= contains(build, "group.esploro", "Regulus BOM / module declared", out);
        }

        if (Files.exists(appYaml)) {
            String yaml = readUtf8(appYaml, out);
            ok &= contains(yaml, "regulus:", "Regulus YAML root present", out);
            ok &= contains(yaml, "compliance:", "compliance section present", out);
            ok &= contains(yaml, "profiles:", "profiles declared", out);
        }

        if (ok) {
            out.println("regulus doctor: OK");
            return 0;
        }
        out.println();
        out.println("Some checks failed. See above. For details: https://github.com/esploro-group/regulus/blob/main/documentation/docs/reference/cli.md");
        return 1;
    }

    /**
     * Spring Boot reads {@code application.yaml} and {@code application.yml} alike. Prefer
     * {@code .yaml}; when neither exists, return the {@code .yaml} path so the missing-file
     * message keeps naming it.
     */
    private static Path findApplicationYaml(Path resourcesDir) {
        Path yaml = resourcesDir.resolve("application.yaml");
        Path yml = resourcesDir.resolve("application.yml");
        return !Files.exists(yaml) && Files.exists(yml) ? yml : yaml;
    }

    private boolean check(Path file, String label, PrintWriter out) {
        if (Files.exists(file)) {
            out.println("✓ " + label + " present");
            return true;
        }
        out.println("✗ " + label + " missing");
        return false;
    }

    private String readUtf8(Path file, PrintWriter out) throws IOException {
                try {
                        return Files.readString(file);
                } catch (MalformedInputException e) {
                        out.println("✗ " + file.getFileName() + " is not valid UTF-8");
                        return null;
                }
        }

        private boolean contains(String body, String needle, String label, PrintWriter out) {
                if (body == null) {
                        return false;
                }
        if (body.contains(needle)) {
            out.println("✓ " + label);
            return true;
        }
        out.println("✗ " + label + " (missing '" + needle + "')");
        return false;
    }
}
