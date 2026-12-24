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
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Imports regulog proof records ({@code <proof_id>.json}) from a directory into
 * {@link GrcEvidenceEnvelope} records, one envelope per rule pack digest.
 */
public final class RegulogProofImporter implements EvidenceImporter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> KNOWN_VERDICT_KEYS = Set.of(
            "schema", "verdict", "compliant", "violations", "principle_assessments",
            "escalation_required", "escalation_reasons", "regulations_cited",
            "regulations_considered", "regulations_retrieved", "derivation_steps",
            "audit_trail", "engines_run", "engines_consistent", "proof_id",
            "verification_time_ms", "profile_defaults", "decision_id", "citations");

    @Override
    public String format() {
        return "regulog-proof-dir";
    }

    @Override
    public List<GrcEvidenceEnvelope> read(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            throw new IOException("not a directory: " + directory);
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        List<GrcEvidenceEnvelope> envelopes = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            try {
                JsonNode record = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
                if (record == null || !record.isObject()) {
                    throw new IOException("expected a JSON object");
                }
                envelopes.addAll(toEnvelopes(record));
            } catch (IOException | RuntimeException e) {
                throw new IOException(name + ": " + e.getMessage(), e);
            }
        }
        return envelopes;
    }

    private List<GrcEvidenceEnvelope> toEnvelopes(JsonNode record) throws IOException {
        String proofId = text(record, "proof_id");
        if (proofId == null) {
            throw new IOException("missing proof_id");
        }
        String evaluatedAt = text(record, "evaluated_at");
        if (evaluatedAt == null) {
            throw new IOException("missing evaluated_at");
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(evaluatedAt);
        } catch (RuntimeException e) {
            throw new IOException("invalid evaluated_at: " + evaluatedAt, e);
        }

        JsonNode verdict = record.path("verdict");
        if (!verdict.isObject()) {
            throw new IOException("missing verdict");
        }
        String verdictValue = text(verdict, "verdict");
        if (verdictValue == null) {
            throw new IOException("missing verdict.verdict");
        }
        String normalizedVerdict = verdictValue.toLowerCase(Locale.ROOT);
        EvidenceKind kind = switch (normalizedVerdict) {
            case "blocked", "escalated", "refused" -> EvidenceKind.POLICY_ENFORCEMENT;
            case "released" -> EvidenceKind.CONTROL_TEST;
            default -> EvidenceKind.CONTROL_TEST;
        };

        String clause = firstCitation(verdict);
        String actor = text(record.path("inputs"), "actor");
        if (actor == null) {
            actor = "regulog";
        }
        String regulogVersion = text(record, "regulog_version");
        String decisionId = text(verdict, "decision_id");

        Map<String, Object> verdictRaw = new LinkedHashMap<>();
        verdict.fields().forEachRemaining(entry -> {
            if (!KNOWN_VERDICT_KEYS.contains(entry.getKey())) {
                verdictRaw.put(entry.getKey(), MAPPER.convertValue(entry.getValue(), Object.class));
            }
        });

        JsonNode digests = record.path("rule_pack_digests");
        if (!digests.isObject() || digests.isEmpty()) {
            throw new IOException("missing rule_pack_digests");
        }

        List<GrcEvidenceEnvelope> envelopes = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> fields = digests.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            Map<String, Object> attributes = new LinkedHashMap<>();
            attributes.put("source", "regulog");
            attributes.put("verdict", verdictValue);
            attributes.put("rule_pack_digest", entry.getValue().asText());
            putIfPresent(attributes, "regulog_version", regulogVersion);
            putIfPresent(attributes, "decision_id", decisionId);
            if (!verdictRaw.isEmpty()) {
                attributes.put("verdict_raw", verdictRaw);
            }
            envelopes.add(new GrcEvidenceEnvelope(
                    proofId,
                    occurredAt,
                    "regulog-rule-pack",
                    entry.getKey(),
                    null,
                    clause,
                    kind,
                    actor,
                    "pass",
                    attributes,
                    null));
        }
        return envelopes;
    }

    private static String firstCitation(JsonNode verdict) {
        for (String key : new String[]{"citations", "regulations_cited"}) {
            JsonNode node = verdict.path(key);
            if (node.isTextual() && !node.asText().isBlank()) {
                return node.asText();
            }
            if (node.isArray() && !node.isEmpty() && node.get(0).isTextual()) {
                return node.get(0).asText();
            }
        }
        return null;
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
