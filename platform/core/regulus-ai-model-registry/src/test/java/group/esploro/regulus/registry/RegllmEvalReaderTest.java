package group.esploro.regulus.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegllmEvalReaderTest {

    private static final String DISCLAIMER =
        "regllm scores citations, grounding and Yes/No verdicts; it does not judge legal correctness";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RegllmEvalReader reader = new RegllmEvalReader(objectMapper);

    @Test
    void readsFixtureIntoTasksAndOverallChecks(@TempDir Path tempDir) throws IOException {
        Path file = copyFixture(tempDir, "regllm-eval.json");

        List<ModelRegistryEntry.ValidationCheck> checks = reader.read(file, Map.of());

        assertThat(checks).hasSize(6);
        assertThat(checks).extracting(ModelRegistryEntry.ValidationCheck::checkId)
            .containsExactly(
                "regllm:qa",
                "regllm:compliance_check",
                "regllm:scenario",
                "regllm:definition",
                "regllm:comparison",
                "regllm:overall"
            );
        assertThat(checks).extracting(ModelRegistryEntry.ValidationCheck::checkName)
            .containsExactly(
                "regllm qa",
                "regllm compliance_check",
                "regllm scenario",
                "regllm definition",
                "regllm comparison",
                "regllm overall"
            );
        assertThat(checks).allSatisfy(check -> {
            assertThat(check.checkType()).isEqualTo("ACCURACY");
            assertThat(check.status()).isEqualTo("WARNING");
            assertThat(check.message()).contains(DISCLAIMER);
            assertThat(check.metrics()).containsKey("n").containsKey("score")
                .containsKey("citation").containsKey("grounding");
        });
        assertThat(checks.get(0).metrics()).containsEntry("n", 6)
            .containsEntry("score", 0.78)
            .containsEntry("citation", 0.83)
            .containsEntry("grounding", 0.7)
            .doesNotContainKey("verdict");
        assertThat(checks.get(1).metrics()).containsEntry("verdict", 1.0);
        assertThat(checks.get(5).metrics()).containsEntry("n", 11)
            .containsEntry("score", 0.81)
            .containsEntry("verdict", 1.0);
    }

    @Test
    void appliesThresholdsWithDecimalComparison(@TempDir Path tempDir) throws IOException {
        Path file = copyFixture(tempDir, "regllm-eval.json");
        Map<String, Double> thresholds = Map.of(
            "qa", 0.78,               // equal to score -> PASSED
            "compliance_check", 0.96, // above score -> FAILED
            "scenario", 0.5,          // below score -> PASSED
            "overall", 0.8            // below score -> PASSED
        );

        List<ModelRegistryEntry.ValidationCheck> checks = reader.read(file, thresholds);

        assertThat(checks).extracting(ModelRegistryEntry.ValidationCheck::checkId)
            .containsExactly(
                "regllm:qa", "regllm:compliance_check", "regllm:scenario",
                "regllm:definition", "regllm:comparison", "regllm:overall"
            );
        assertThat(checks).extracting(ModelRegistryEntry.ValidationCheck::status)
            .containsExactly("PASSED", "FAILED", "PASSED", "WARNING", "WARNING", "PASSED");
        assertThat(checks.get(0).message()).contains("threshold 0.78");
        assertThat(checks.get(1).message()).contains("threshold 0.96");
    }

    @Test
    void marksOverallWarningWhenRecordsAreMissingEvenWithThreshold(@TempDir Path tempDir) throws IOException {
        ObjectNode report = (ObjectNode) readResourceJson("/regllm/regllm-eval.json");
        report.put("missing", 3);
        report.put("scored", 8);
        Path file = tempDir.resolve("with-missing.json");
        Files.writeString(file, objectMapper.writeValueAsString(report));

        List<ModelRegistryEntry.ValidationCheck> checks =
            reader.read(file, Map.of("overall", 0.5));

        assertThat(checks.get(5).checkId()).isEqualTo("regllm:overall");
        assertThat(checks.get(5).status()).isEqualTo("WARNING");
        assertThat(checks.get(5).message()).contains("3 records had no answer");
    }

    @Test
    void rejectsMalformedJsonAndMissingOverall(@TempDir Path tempDir) throws IOException {
        Path malformed = tempDir.resolve("malformed.json");
        Files.writeString(malformed, "{not json");
        assertThatThrownBy(() -> reader.read(malformed, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Malformed regllm eval report");

        ObjectNode noOverall = (ObjectNode) readResourceJson("/regllm/regllm-eval.json");
        noOverall.remove("overall");
        Path noOverallFile = tempDir.resolve("no-overall.json");
        Files.writeString(noOverallFile, objectMapper.writeValueAsString(noOverall));
        assertThatThrownBy(() -> reader.read(noOverallFile, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("overall");
    }

    @Test
    void feedsChecksIntoInMemoryModelRegistryValidationAuditHistory(@TempDir Path tempDir) throws IOException {
        Path file = copyFixture(tempDir, "regllm-eval.json");
        List<ModelRegistryEntry.ValidationCheck> checks = reader.read(file, Map.of("qa", 0.75));
        Map<String, Object> results = Map.of("regllm", reader.readRaw(file));

        InMemoryModelRegistry registry = new InMemoryModelRegistry();
        registry.register(ModelRegistryEntry.builder()
            .modelId("reg-gemini-finetuned")
            .name("reg-gemini-finetuned")
            .version("1.0")
            .build());

        ModelRegistryEntry.Validation validation = new ModelRegistryEntry.Validation(
            Instant.now(), Instant.now().plusSeconds(86400), "PENDING", "regllm-eval", checks, results);
        registry.recordValidation("reg-gemini-finetuned", validation);

        assertThat(registry.getAuditHistory("reg-gemini-finetuned"))
            .anySatisfy(entry -> {
                assertThat(entry.action()).isEqualTo("VALIDATION");
                assertThat(entry.changedBy()).isEqualTo("regllm-eval");
                assertThat(entry.details()).containsEntry("checks", 6);
            });
        ModelRegistryEntry updated = registry.getById("reg-gemini-finetuned").orElseThrow();
        assertThat(updated.validation().checks()).hasSize(6);
        assertThat(updated.validation().results()).containsKey("regllm");
    }

    @Test
    void readRawKeepsFullReport(@TempDir Path tempDir) throws IOException {
        Path file = copyFixture(tempDir, "regllm-eval.json");
        Map<String, Object> raw = reader.readRaw(file);
        assertThat(raw).containsKeys("overall", "by_task", "scored", "missing");
        assertThat(raw.get("scored")).isEqualTo(11);
        @SuppressWarnings("unchecked")
        Map<String, Object> byTask = (Map<String, Object>) raw.get("by_task");
        assertThat(byTask).containsKey("qa").containsKey("compliance_check");
    }

    private JsonNode readResourceJson(String path) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertThat(in).as("resource %s", path).isNotNull();
            return objectMapper.readTree(in);
        }
    }

    private Path copyFixture(Path tempDir, String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/regllm/" + name)) {
            assertThat(in).isNotNull();
            Path out = tempDir.resolve(name);
            Files.copy(in, out);
            return out;
        }
    }
}
