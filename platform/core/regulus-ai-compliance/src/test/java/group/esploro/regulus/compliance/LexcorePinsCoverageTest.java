package group.esploro.regulus.compliance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.compliance.profile.DoraProfile;
import group.esploro.regulus.compliance.profile.EuAiActProfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every EU AI Act and DORA control binding must be pinned to lexcore provision
 * hashes, so adding a binding without pins fails the build.
 */
class LexcorePinsCoverageTest {

    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String LEXCORE_COMMIT = "f9071d69e2e25971211cfac9c91963834aef4d4c";

    // Annex III is not present in the lexcore 32024R1689 corpus at the pinned commit.
    private static final Set<String> UNPINNABLE_BINDINGS = Set.of(
            "eu-ai-act|annex-iii-classification|Annex III");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static String key(String profile, String mechanism, String clause) {
        return profile + "|" + mechanism + "|" + clause;
    }

    private static JsonNode pins() throws IOException {
        try (InputStream in = LexcorePinsCoverageTest.class.getClassLoader()
                .getResourceAsStream("lexcore-pins.json")) {
            assertThat(in).as("lexcore-pins.json on the test classpath").isNotNull();
            return MAPPER.readTree(in);
        }
    }

    private static Map<String, JsonNode> bindingsByKey(JsonNode root) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode binding : root.get("bindings")) {
            String key = key(binding.get("profile").asText(),
                    binding.get("mechanism").asText(),
                    binding.get("clause").asText());
            assertThat(out).as("duplicate binding entry %s", key).doesNotContainKey(key);
            out.put(key, binding);
        }
        return out;
    }

    @Test
    void pinsFileIsBoundToThePinnedLexcoreCommit() throws IOException {
        assertThat(pins().get("lexcore_commit").asText()).isEqualTo(LEXCORE_COMMIT);
    }

    @Test
    void everyEuAiActAndDoraBindingHasPins() throws IOException {
        Map<String, JsonNode> recorded = bindingsByKey(pins());
        Map<String, JsonNode> expected = new LinkedHashMap<>();
        for (ComplianceProfile profile : List.of(new EuAiActProfile(), new DoraProfile())) {
            for (ControlBinding binding : profile.controls()) {
                expected.put(key(profile.id(), binding.mechanism(), binding.clause()), null);
            }
        }

        assertThat(recorded.keySet())
                .as("pins file covers exactly the EU AI Act and DORA control bindings")
                .isEqualTo(expected.keySet());
        for (String k : expected.keySet()) {
            JsonNode pins = recorded.get(k).get("pins");
            assertThat(pins != null && pins.isArray())
                    .as("pins array for %s", k)
                    .isTrue();
            if (UNPINNABLE_BINDINGS.contains(k)) {
                assertThat(recorded.get(k).get("note").asText())
                        .as("reason why %s has no pins", k)
                        .isNotBlank();
            } else {
                assertThat(pins.size()).as("non-empty pins for %s", k).isPositive();
            }
        }
    }

    @Test
    void pinsAreWellFormedAndNeverReferenceEmptyText() throws IOException {
        Set<String> seen = new HashSet<>();
        List<String> problems = new ArrayList<>();
        for (JsonNode binding : pins().get("bindings")) {
            String label = binding.get("profile").asText() + ":" + binding.get("mechanism").asText();
            for (JsonNode pin : binding.get("pins")) {
                String id = pin.get("id").asText();
                String sha = pin.get("sha256").asText();
                if (!id.contains(":") || !seen.add(id)) {
                    problems.add(label + ": invalid or duplicate provision id " + id);
                }
                if (!SHA256.matcher(sha).matches() || EMPTY_SHA256.equals(sha)) {
                    problems.add(label + ": invalid or empty-text sha256 for " + id);
                }
            }
        }
        assertThat(problems).isEmpty();
    }
}
