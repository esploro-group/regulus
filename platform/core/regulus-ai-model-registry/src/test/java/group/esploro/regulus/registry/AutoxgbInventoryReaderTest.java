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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AutoxgbInventoryReaderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AutoxgbInventoryReader reader = new AutoxgbInventoryReader(objectMapper);

    @Test
    void fixtureConformsToBundledAutoxgbInventorySchema() throws IOException {
        JsonNode schema = readResourceJson("/autoxgb/inventory.schema.json");
        JsonNode fixture = readResourceJson("/autoxgb/credit_default_inventory.json");

        assertThat(fixture.isObject()).isTrue();

        Set<String> requiredFields = new HashSet<>();
        for (JsonNode req : schema.get("required")) {
            requiredFields.add(req.asText());
        }
        Set<String> actualFields = new HashSet<>();
        fixture.fieldNames().forEachRemaining(actualFields::add);

        assertThat(actualFields).containsExactlyInAnyOrderElementsOf(requiredFields);
        assertThat(fixture.get("technology").asText())
            .isEqualTo(schema.get("properties").get("technology").get("const").asText());
        assertThat(fixture.get("missing"))
            .isEqualTo(schema.get("properties").get("missing").get("const"));
        assertThat(fixture.get("requires_institution_input"))
            .isEqualTo(schema.get("properties").get("requires_institution_input").get("const"));
        assertThat(fixture.get("version_history").size()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void readsBinaryClassificationInventoryFixture(@TempDir Path tempDir) throws IOException {
        Path file = copyFixture(tempDir, "credit_default_inventory.json");

        ModelRegistryEntry entry = reader.read(file);

        assertThat(entry.modelId()).isEqualTo("credit_default_v1");
        assertThat(entry.name()).isEqualTo("credit_default_v1");
        assertThat(entry.version()).isEqualTo("0.2.0");
        assertThat(entry.type()).isEqualTo(ModelRegistryEntry.ModelType.CLASSIFICATION);
        assertThat(entry.riskTier()).isNull();
        assertThat(entry.status()).isEqualTo(ModelRegistryEntry.ModelStatus.DEVELOPMENT);
        assertThat(entry.description()).isNull();
        assertThat(entry.ownership()).isNotNull();
        assertThat(entry.ownership().modelOwner()).isNull();
        assertThat(entry.ownership().validationTeam()).isNull();
        assertThat(entry.dataLineage())
            .containsExactly("a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0");

        assertThat(entry.metadata()).containsKeys("autoxgb", "requires_institution_input");
        @SuppressWarnings("unchecked")
        Map<String, Object> rawRecord = (Map<String, Object>) entry.metadata().get("autoxgb");
        assertThat(rawRecord).containsEntry("model_id", "credit_default_v1");
        assertThat(rawRecord).containsEntry("technology", "XGBoost");
        assertThat(entry.metadata().get("requires_institution_input")).isEqualTo(List.of(
            "intended_use",
            "accountable_owner",
            "approver",
            "risk_tier",
            "autonomy",
            "human_involvement"
        ));
    }

    @Test
    void mapsMulticlassRegressionAndOptionalInstitutionFields(@TempDir Path tempDir) throws IOException {
        ObjectNode multiclass = (ObjectNode) readResourceJson("/autoxgb/credit_default_inventory.json");
        multiclass.put("task", "multiclass");
        multiclass.put("intended_use", "Retail credit underwriting");
        multiclass.put("accountable_owner", "head-of-credit-risk");
        multiclass.put("approver", "model-risk-committee");
        multiclass.putNull("source_sha256");

        Path multiclassFile = tempDir.resolve("multiclass.json");
        Files.writeString(multiclassFile, objectMapper.writeValueAsString(multiclass));

        ModelRegistryEntry mcEntry = reader.read(multiclassFile);
        assertThat(mcEntry.type()).isEqualTo(ModelRegistryEntry.ModelType.CLASSIFICATION);
        assertThat(mcEntry.description()).isEqualTo("Retail credit underwriting");
        assertThat(mcEntry.ownership().modelOwner()).isEqualTo("head-of-credit-risk");
        assertThat(mcEntry.ownership().validationTeam()).isEqualTo("model-risk-committee");
        assertThat(mcEntry.dataLineage()).isEmpty();

        ObjectNode regression = (ObjectNode) readResourceJson("/autoxgb/credit_default_inventory.json");
        regression.put("task", "regression");
        Path regressionFile = tempDir.resolve("regression.json");
        Files.writeString(regressionFile, objectMapper.writeValueAsString(regression));

        ModelRegistryEntry regEntry = reader.read(regressionFile);
        assertThat(regEntry.type()).isEqualTo(ModelRegistryEntry.ModelType.REGRESSION);
    }

    @Test
    void rejectsUnknownTaskAndNamesTheValue(@TempDir Path tempDir) throws IOException {
        ObjectNode invalid = (ObjectNode) readResourceJson("/autoxgb/credit_default_inventory.json");
        invalid.put("task", "survival_ranking");

        Path invalidFile = tempDir.resolve("invalid.json");
        Files.writeString(invalidFile, objectMapper.writeValueAsString(invalid));

        assertThatThrownBy(() -> reader.read(invalidFile))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("survival_ranking");
    }

    private JsonNode readResourceJson(String path) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertThat(in).as("resource %s", path).isNotNull();
            return objectMapper.readTree(in);
        }
    }

    private Path copyFixture(Path tempDir, String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/autoxgb/" + name)) {
            assertThat(in).isNotNull();
            Path out = tempDir.resolve(name);
            Files.copy(in, out);
            return out;
        }
    }
}
