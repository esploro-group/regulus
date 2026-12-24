package group.esploro.regulus.grc.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Imports closegate's ECS-style JSON Lines audit export into {@link GrcEvidenceEnvelope} records.
 * Each line is one evidence envelope; no closegate classes or packages are required.
 */
public final class ClosegateEcsImporter implements EvidenceImporter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String format() {
        return "closegate-ecs-jsonl";
    }

    @Override
    public List<GrcEvidenceEnvelope> read(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<GrcEvidenceEnvelope> envelopes = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            int lineNumber = i + 1;
            String line = lines.get(i);
            if (line.isBlank()) {
                continue;
            }
            try {
                JsonNode row = MAPPER.readTree(line);
                if (row == null || !row.isObject()) {
                    throw new IOException("expected a JSON object");
                }
                envelopes.add(toEnvelope(row));
            } catch (IOException | RuntimeException e) {
                throw new IOException("line " + lineNumber + ": " + e.getMessage(), e);
            }
        }
        return envelopes;
    }

    private GrcEvidenceEnvelope toEnvelope(JsonNode row) throws IOException {
        JsonNode event = row.path("event");
        JsonNode user = row.path("user");
        JsonNode rule = row.path("rule");

        String eventId = text(event, "id");
        if (eventId == null) {
            throw new IOException("missing event.id");
        }
        String timestamp = text(row, "@timestamp");
        if (timestamp == null) {
            throw new IOException("missing @timestamp");
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(timestamp);
        } catch (RuntimeException e) {
            throw new IOException("invalid @timestamp: " + timestamp, e);
        }

        String eventAction = text(event, "action");
        String ruleName = text(rule, "name");
        String controlId = ruleName != null ? ruleName : eventAction;

        EvidenceKind kind;
        if (hasDeniedType(event.path("type"))) {
            kind = EvidenceKind.POLICY_ENFORCEMENT;
        } else if ("OUTBOX_DEAD_LETTER".equals(eventAction)) {
            kind = EvidenceKind.INCIDENT;
        } else {
            kind = EvidenceKind.CONTROL_TEST;
        }
        String result = kind == EvidenceKind.INCIDENT ? "fail" : "pass";

        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("source", "closegate");
        putIfPresent(attributes, "sequence", text(event, "sequence"));
        putIfPresent(attributes, "event_action", eventAction);
        putIfPresent(attributes, "rule_text", text(rule, "description"));
        putIfPresent(attributes, "rule_source", text(rule, "reference"));

        return new GrcEvidenceEnvelope(
                eventId,
                occurredAt,
                "closegate-policy",
                controlId,
                null,
                null,
                kind,
                text(user, "id"),
                result,
                attributes,
                null);
    }

    private static boolean hasDeniedType(JsonNode eventType) {
        if (eventType.isTextual()) {
            return eventType.asText().toLowerCase(Locale.ROOT).contains("denied");
        }
        if (eventType.isArray()) {
            for (JsonNode item : eventType) {
                if (item.isTextual() && item.asText().toLowerCase(Locale.ROOT).contains("denied")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = parent.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static void putIfPresent(Map<String, Object> attributes, String key, String value) {
        if (value != null) {
            attributes.put(key, value);
        }
    }
}
