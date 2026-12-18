package group.esploro.regulus.adk.plugins;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the built-in pattern table in {@code documentation/docs/plugins/privacy.md} against
 * drifting out of sync with {@link RegulusPrivacyPlugin.BuiltInPattern}.
 */
class PrivacyDocsTableTest {

    private static final Pattern TABLE_ROW = Pattern.compile("^\\|\\s+`([A-Z_]+)`\\s+\\|");
    private static final String DOC_PATH = "documentation/docs/plugins/privacy.md";

    @Test
    void theDocsTableListsExactlyEveryBuiltInPattern() throws IOException {
        var documented = readPatternNamesFromDocs();
        var builtins = EnumSet.allOf(RegulusPrivacyPlugin.BuiltInPattern.class).stream()
                .map(Enum::name)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Set<String> missingFromDocs = new LinkedHashSet<>(builtins);
        missingFromDocs.removeAll(documented);
        Set<String> missingFromEnum = new LinkedHashSet<>(documented);
        missingFromEnum.removeAll(builtins);

        assertThat(missingFromDocs)
                .as("built-in patterns with no row in %s", DOC_PATH)
                .isEmpty();
        assertThat(missingFromEnum)
                .as("table rows in %s with no BuiltInPattern value", DOC_PATH)
                .isEmpty();
        assertThat(documented)
                .as("documented pattern names")
                .containsExactlyInAnyOrderElementsOf(builtins);
    }

    /** Resolves the repository root by walking up from the module's working directory. */
    private static Set<String> readPatternNamesFromDocs() throws IOException {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        Path doc = null;
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve(DOC_PATH);
            if (Files.isRegularFile(candidate)) {
                doc = candidate;
                break;
            }
            dir = dir.getParent();
        }
        assertThat(doc)
                .as("could not find %s above the working directory", DOC_PATH)
                .isNotNull();

        Set<String> names = new LinkedHashSet<>();
        List<String> lines = Files.readAllLines(doc, StandardCharsets.UTF_8);
        for (String line : lines) {
            Matcher m = TABLE_ROW.matcher(line);
            if (m.find()) {
                names.add(m.group(1));
            }
        }
        return names;
    }
}
