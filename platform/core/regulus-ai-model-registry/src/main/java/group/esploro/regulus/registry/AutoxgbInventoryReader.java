package group.esploro.regulus.registry;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Reads an AutoXGBoost model inventory JSON record ({@code autoxgb inventory MODEL_ID --json})
 * into a Regulus {@link ModelRegistryEntry}.
 */
public class AutoxgbInventoryReader {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;

    public AutoxgbInventoryReader() {
        this(new ObjectMapper());
    }

    public AutoxgbInventoryReader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    /**
     * Parses an AutoXGBoost inventory JSON file and maps it to a {@link ModelRegistryEntry}.
     */
    public ModelRegistryEntry read(Path json) throws IOException {
        Objects.requireNonNull(json, "json");
        String content = Files.readString(json);
        JsonNode root = objectMapper.readTree(content);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("AutoXGBoost inventory record must be a JSON object");
        }

        String modelId = textOrNull(root.get("model_id"));
        String version = extractLatestVersion(root.get("version_history"));
        ModelRegistryEntry.ModelType type = mapTask(textOrNull(root.get("task")));
        String description = textOrNull(root.get("intended_use"));

        String accountableOwner = textOrNull(root.get("accountable_owner"));
        String approver = textOrNull(root.get("approver"));
        ModelRegistryEntry.Ownership ownership = new ModelRegistryEntry.Ownership(
            accountableOwner,
            null,
            null,
            approver,
            null,
            List.of()
        );

        String sourceSha256 = textOrNull(root.get("source_sha256"));
        List<String> dataLineage = sourceSha256 != null ? List.of(sourceSha256) : List.of();

        Map<String, Object> rawRecord = objectMapper.convertValue(root, MAP_TYPE);
        List<String> missingFields = extractStringList(root.get("missing"));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("autoxgb", rawRecord);
        metadata.put("requires_institution_input", missingFields);

        return ModelRegistryEntry.builder()
            .modelId(modelId)
            .name(modelId)
            .version(version)
            .description(description)
            .type(type)
            .riskTier(null)
            .status(ModelRegistryEntry.ModelStatus.DEVELOPMENT)
            .ownership(ownership)
            .dataLineage(dataLineage)
            .metadata(Map.copyOf(metadata))
            .build();
    }

    private static ModelRegistryEntry.ModelType mapTask(String task) {
        if (task == null || task.isBlank()) {
            throw new IllegalArgumentException("Unknown or missing AutoXGBoost task: " + task);
        }
        return switch (task.toLowerCase(Locale.ROOT)) {
            case "binary", "multiclass", "classification", "binary_classification", "multiclass_classification" ->
                ModelRegistryEntry.ModelType.CLASSIFICATION;
            case "regression" -> ModelRegistryEntry.ModelType.REGRESSION;
            default -> throw new IllegalArgumentException("Unsupported AutoXGBoost task: " + task);
        };
    }

    private static String extractLatestVersion(JsonNode versionHistory) {
        if (versionHistory == null || !versionHistory.isArray() || versionHistory.isEmpty()) {
            return null;
        }
        JsonNode last = versionHistory.get(versionHistory.size() - 1);
        return last != null && last.isObject() ? textOrNull(last.get("autoxgb")) : null;
    }

    private static List<String> extractStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> items = new java.util.ArrayList<>(node.size());
        for (JsonNode item : node) {
            if (item != null && item.isTextual()) {
                items.add(item.asText());
            }
        }
        return List.copyOf(items);
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.isTextual() ? node.asText() : node.asText();
    }
}
