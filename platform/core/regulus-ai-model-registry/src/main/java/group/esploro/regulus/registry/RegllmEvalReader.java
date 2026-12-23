package group.esploro.regulus.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads a {@code regllm eval PREDICTIONS --records RECORDS --json} report into a list of
 * {@link ModelRegistryEntry.ValidationCheck}s.
 *
 * <p>A regllm score covers citations, grounding and Yes/No verdicts. It is one input to
 * model validation, not a legal-correctness check, so this reader never sets
 * {@code Validation.validationStatus}: the caller assembles the {@link ModelRegistryEntry.Validation}
 * and can keep the raw report under {@code results.get("regllm")} using {@link #readRaw(Path)}.
 */
public class RegllmEvalReader {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String CHECK_TYPE = "ACCURACY";
    private static final String DISCLAIMER =
        "regllm scores citations, grounding and Yes/No verdicts; it does not judge legal correctness";
    private static final String PASSED = "PASSED";
    private static final String FAILED = "FAILED";
    private static final String WARNING = "WARNING";

    private final ObjectMapper objectMapper;

    public RegllmEvalReader() {
        this(new ObjectMapper());
    }

    public RegllmEvalReader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    /**
     * Maps each task in {@code by_task} plus {@code overall} to one validation check.
     * A threshold in {@code minScoreByTask} yields {@code PASSED} (at or above) or
     * {@code FAILED} (below); a task without a threshold yields {@code WARNING}.
     */
    public List<ModelRegistryEntry.ValidationCheck> read(Path evalJson, Map<String, Double> minScoreByTask)
        throws IOException {
        Objects.requireNonNull(evalJson, "evalJson");
        Map<String, Double> thresholds = minScoreByTask == null ? Map.of() : minScoreByTask;
        JsonNode root = parseObject(evalJson);

        JsonNode overall = root.get("overall");
        if (overall == null || !overall.isObject()) {
            throw new IllegalArgumentException("regllm eval report is missing an 'overall' object");
        }
        JsonNode byTask = root.get("by_task");
        if (byTask != null && !byTask.isNull() && !byTask.isObject()) {
            throw new IllegalArgumentException("regllm eval report 'by_task' must be an object");
        }
        int missing = extractMissing(root.get("missing"));

        List<ModelRegistryEntry.ValidationCheck> checks = new ArrayList<>();
        if (byTask != null && byTask.isObject()) {
            var fields = byTask.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String task = field.getKey();
                JsonNode taskReport = field.getValue();
                if (!taskReport.isObject()) {
                    throw new IllegalArgumentException("regllm eval report by_task['" + task + "'] must be an object");
                }
                Double threshold = thresholds.get(task);
                String status = statusFor(taskReport.get("score"), threshold);
                String message = messageFor(threshold, taskReport.get("score"), null);
                checks.add(check("regllm:" + task, "regllm " + task, status, message, taskReport));
            }
        }

        Double overallThreshold = thresholds.get("overall");
        String overallStatus = missing > 0 ? WARNING : statusFor(overall.get("score"), overallThreshold);
        String overallMessage = messageFor(overallThreshold, overall.get("score"), missing);
        checks.add(check("regllm:overall", "regllm overall", overallStatus, overallMessage, overall));

        return List.copyOf(checks);
    }

    /**
     * Returns the raw report as a plain map for storage under {@code results.get("regllm")}.
     */
    public Map<String, Object> readRaw(Path evalJson) throws IOException {
        Objects.requireNonNull(evalJson, "evalJson");
        JsonNode root = parseObject(evalJson);
        return objectMapper.convertValue(root, MAP_TYPE);
    }

    private JsonNode parseObject(Path evalJson) throws IOException {
        String content = Files.readString(evalJson);
        JsonNode root;
        try {
            root = objectMapper.readTree(content);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Malformed regllm eval report: " + e.getOriginalMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("regllm eval report must be a JSON object");
        }
        return root;
    }

    private static int extractMissing(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0;
        }
        if (!node.isIntegralNumber() || node.asInt() < 0) {
            throw new IllegalArgumentException("regllm eval report 'missing' must be a non-negative integer");
        }
        return node.asInt();
    }

    private static String statusFor(JsonNode score, Double threshold) {
        if (threshold == null) {
            return WARNING;
        }
        if (score == null || !score.isNumber()) {
            return FAILED;
        }
        return score.asDouble() >= threshold ? PASSED : FAILED;
    }

    private static String messageFor(Double threshold, JsonNode score, Integer missing) {
        StringBuilder message = new StringBuilder(DISCLAIMER);
        if (threshold != null) {
            message.append("; threshold ").append(threshold);
            if (score == null || !score.isNumber()) {
                message.append("; score missing or non-numeric");
            }
        }
        if (missing != null && missing > 0) {
            message.append("; ").append(missing).append(" records had no answer");
        }
        return message.toString();
    }

    private static ModelRegistryEntry.ValidationCheck check(
        String checkId, String checkName, String status, String message, JsonNode report) {
        return new ModelRegistryEntry.ValidationCheck(
            checkId,
            checkName,
            CHECK_TYPE,
            status,
            message,
            metrics(report)
        );
    }

    private static Map<String, Object> metrics(JsonNode report) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        for (String field : List.of("n", "score", "citation", "grounding", "verdict")) {
            JsonNode value = report.get(field);
            if (value == null || value.isNull()) {
                continue;
            }
            if (!value.isNumber()) {
                throw new IllegalArgumentException("regllm eval report metric '" + field + "' must be a number");
            }
            if ("n".equals(field) && value.isIntegralNumber()) {
                metrics.put(field, value.asInt());
            } else {
                metrics.put(field, value.asDouble());
            }
        }
        return Map.copyOf(metrics);
    }
}
