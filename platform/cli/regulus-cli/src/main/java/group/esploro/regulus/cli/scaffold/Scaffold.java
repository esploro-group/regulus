package group.esploro.regulus.cli.scaffold;

import group.esploro.regulus.cli.BuildInfo;

import group.esploro.regulus.cli.RegulusCli;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/**
 * Produces a working ADK + Regulus project from a {@link ScaffoldRequest}.
 *
 * <p>Templates live under {@code resources/templates/*.tmpl} and use a
 * deliberately minimal {@code {{name}}} substitution scheme — no Mustache
 * dependency, no Velocity, just {@link String#replace}. The full template
 * keys are documented on {@link #render}.
 */
public final class Scaffold {

    public static final String DEFAULT_REGULUS_VERSION = RegulusCli.VERSION;
    public static final String DEFAULT_ADK_VERSION     = BuildInfo.ADK_VERSION;

    public int create(ScaffoldRequest req) throws IOException {
        return create(req, new PrintWriter(System.out, true), new PrintWriter(System.err, true));
    }

    public int create(ScaffoldRequest req, PrintWriter out, PrintWriter err) throws IOException {
        Path target = req.parentDir().toAbsolutePath().resolve(req.name()).normalize();
        if (Files.exists(target) && !req.force()) {
            err.println("regulus init: directory exists: " + target);
            err.println("  pass --force to overwrite, or pick a different name.");
            err.flush();
            return 2;
        }
        Files.createDirectories(target);

        Map<String, String> vars = vars(req);

        write(target, "build.gradle.kts",                                vars, "build.gradle.kts.tmpl");
        write(target, "settings.gradle.kts",                             vars, "settings.gradle.kts.tmpl");
        write(target, "gradle.properties",                               vars, "gradle.properties.tmpl");
        write(target, ".gitignore",                                      vars, "gitignore.tmpl");
        write(target, "README.md",                                       vars, "README.md.tmpl");
        write(target, "src/main/resources/application.yaml",             vars, "application.yaml.tmpl");
        write(target, "src/main/resources/logback.xml",                  vars, "logback.xml.tmpl");

        String pkgPath = req.javaPackage().replace('.', '/');
        write(target, "src/main/java/" + pkgPath + "/AgentApplication.java",
                vars, "AgentApplication.java.tmpl");
        write(target, "src/main/java/" + pkgPath + "/ChatController.java",
                vars, "ChatController.java.tmpl");

        // Complete Gradle wrapper (scripts + jar + properties), bundled in the
        // CLI jar so the scaffold runs with only JDK 21 — no local Gradle needed.
        copyResource(target, "gradlew", "/wrapper/gradlew");
        copyResource(target, "gradlew.bat", "/wrapper/gradlew.bat");
        copyResource(target, "gradle/wrapper/gradle-wrapper.jar", "/wrapper/gradle-wrapper.jar.bin");
        copyResource(target, "gradle/wrapper/gradle-wrapper.properties", "/wrapper/gradle-wrapper.properties");
        // Make gradlew executable on POSIX
        try { target.resolve("gradlew").toFile().setExecutable(true); } catch (Exception ignored) {}

        printSummary(target, req, out);
        return 0;
    }

    private static Map<String, String> vars(ScaffoldRequest req) {
        Map<String, String> v = new HashMap<>();
        v.put("name", req.name());
        v.put("package", req.javaPackage());
        v.put("region", req.region());
        v.put("regulusVersion", req.regulusVersion());
        v.put("adkVersion", req.adkVersion());
        v.put("grcAdapter", req.grcAdapter());
        v.put("profilesYaml", yamlList(req.profiles()));
        v.put("frameworksYaml", yamlList(req.frameworks()));
        v.put("profilesCsv", String.join(",", req.profiles()));
        v.put("frameworksCsv", String.join(",", req.frameworks()));
        v.put("grcYamlBlock", grcYamlBlock(req.grcAdapter()));
        return v;
    }

    private static String yamlList(java.util.List<String> items) {
        if (items == null || items.isEmpty()) return "[]";
        return "[" + String.join(", ", items) + "]";
    }

    /** Renders the grc.* YAML block based on the chosen adapter. */
    private static String grcYamlBlock(String adapter) {
        return switch (adapter) {
            case "stdout"        -> "    stdout: true";
            case "kafka"         -> indentUnderGrc("""
                    stdout: false
                    # See Operations → Audit retention runbook for Kafka wiring.""");
            case "servicenow-irm" -> indentUnderGrc("""
                    servicenow-irm:
                      enabled: true
                      base-uri: ${SERVICENOW_URI}
                      bearer-token: ${SERVICENOW_TOKEN}""");
            case "onetrust-ai-gov" -> indentUnderGrc("""
                    onetrust-ai-gov:
                      enabled: true
                      base-uri: ${ONETRUST_URI}
                      api-key: ${ONETRUST_API_KEY}""");
            case "metricstream"   -> indentUnderGrc("""
                    metricstream:
                      enabled: true
                      base-uri: ${METRICSTREAM_URI}
                      auth-token: ${METRICSTREAM_TOKEN}""");
            case "webhook"        -> indentUnderGrc("""
                    webhook:
                      enabled: true
                      endpoint: ${REGULUS_WEBHOOK_ENDPOINT}
                      hmac-key-hex: ${REGULUS_WEBHOOK_HMAC_KEY}""");
            default               -> "    stdout: true";
        };
    }

    /**
     * Text blocks drop their shared leading whitespace, so the adapter settings start at column 0.
     * Indent every line by four spaces so it sits under {@code grc:} like the {@code stdout} case.
     */
    private static String indentUnderGrc(String block) {
        String indented = block.indent(4);
        return indented.substring(0, indented.length() - 1);
    }

    private static void write(Path target, String relPath, Map<String, String> vars, String template) throws IOException {
        Path out = target.resolve(relPath);
        Files.createDirectories(out.getParent() != null ? out.getParent() : target);
        String body = render(loadTemplate(template), vars);
        Files.writeString(out, body, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    /**
     * Substitutes {@code {{key}}} occurrences from the vars map.
     * Templates use this exact form — no spaces inside the braces.
     */
    static String render(String template, Map<String, String> vars) {
        String body = template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            body = body.replace("{{" + e.getKey() + "}}", e.getValue() != null ? e.getValue() : "");
        }
        return body;
    }

    private static void copyResource(Path target, String relPath, String resource) throws IOException {
        Path out = target.resolve(relPath);
        Files.createDirectories(out.getParent() != null ? out.getParent() : target);
        try (InputStream in = Scaffold.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Resource not found on classpath: " + resource);
            Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String loadTemplate(String resource) throws IOException {
        try (InputStream in = Scaffold.class.getResourceAsStream("/templates/" + resource)) {
            if (in == null) throw new IOException("Template not found on classpath: " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void printSummary(Path target, ScaffoldRequest req, PrintWriter out) {
        out.println();
        out.println("✓ created " + target);
        out.println("  profiles:   " + String.join(", ", req.profiles()));
        if (!req.frameworks().isEmpty()) {
            out.println("  frameworks: " + String.join(", ", req.frameworks()));
        }
        out.println("  region:     " + req.region());
        out.println("  grc:        " + req.grcAdapter());
        out.println();
        out.println("Next steps:");
        out.println("  cd " + target.getFileName() + " && ./gradlew bootRun");
        out.println();
        out.println("Docs:   https://github.com/esploro-group/regulus/tree/main/documentation/docs");
        out.println("Issues: https://github.com/esploro-group/regulus/issues");
        out.flush();
    }
}
