package group.esploro.regulus.privacy.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import group.esploro.regulus.privacy.model.RedactionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Privacy filter that redacts sensitive fields using JSONPath expressions.
 * Supports configurable paths and replacement strategies.
 *
 * <p>Rule paths use this subset of JSONPath:
 * <pre>
 *   path    := "$" segment+ | name segment*
 *   segment := "." name | "[" index "]" | "[*]"
 *   index   := one or more digits (zero-based)
 * </pre>
 * where {@code name} is a field name that does not contain {@code . [ ] * ' "}.
 * {@code [n]} selects one array element and {@code [*]} selects every element of an
 * array (or every member value of an object); segments can be combined freely, for
 * example {@code $.users[*].ssn}, {@code $.users[0].ssn} or
 * {@code $.accounts[*].holders[*].iban}. A path that matches nothing in a document
 * redacts nothing.
 *
 * <p>Anything outside this subset (recursive descent {@code ..}, filters, slices,
 * unions, negative indices, quoted bracket names, {@code .*}) is rejected with an
 * {@link IllegalArgumentException} when the filter is constructed, so a rule can never
 * be configured that silently matches nothing.
 */
public class JsonPathRedactionFilter implements PrivacyFilter {

    private static final Logger log = LoggerFactory.getLogger(JsonPathRedactionFilter.class);

    private final List<RedactionRule> rules;
    private final List<List<Segment>> compiledPaths;
    private final ObjectMapper objectMapper;

    /**
     * @throws IllegalArgumentException if any rule path is outside the supported
     *         JSONPath subset described on this class
     */
    public JsonPathRedactionFilter(List<RedactionRule> rules) {
        this.rules = new ArrayList<>(rules);
        this.compiledPaths = new ArrayList<>(this.rules.size());
        for (RedactionRule rule : this.rules) {
            compiledPaths.add(parseJsonPath(rule.jsonPath()));
        }
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public String getName() {
        return "jsonpath-redaction";
    }

    @Override
    public RedactionResult redact(String content) {
        if (content == null || content.isBlank()) {
            return RedactionResult.unchanged(content);
        }

        try {
            JsonNode rootNode = objectMapper.readTree(content);
            List<RedactionResult.RedactedField> redactedFields = new ArrayList<>();
            Map<String, Object> metadata = new HashMap<>();

            for (int i = 0; i < rules.size(); i++) {
                redactPath(rootNode, compiledPaths.get(i), 0, rules.get(i), redactedFields);
            }

            String redactedContent = objectMapper.writeValueAsString(rootNode);

            metadata.put("originalLength", content.length());
            metadata.put("redactedLength", redactedContent.length());
            metadata.put("rulesApplied", rules.size());

            return RedactionResult.builder()
                .redactedContent(redactedContent)
                .redactedFields(redactedFields)
                .metadata(metadata)
                .build();

        } catch (JsonProcessingException e) {
            log.warn("Failed to parse content as JSON, returning unchanged", e);
            return RedactionResult.unchanged(content);
        }
    }

    @Override
    public boolean supports(String contentType) {
        return contentType != null &&
            (contentType.contains("json") || contentType.contains("application/json"));
    }

    @Override
    public int getPriority() {
        return 100;
    }

    /** One parsed step of a rule path. */
    private sealed interface Segment permits Field, Index, Wildcard {}

    private record Field(String name) implements Segment {}

    private record Index(int index) implements Segment {}

    private record Wildcard() implements Segment {}

    private void redactPath(JsonNode node, List<Segment> path, int depth,
                            RedactionRule rule, List<RedactionResult.RedactedField> redactedFields) {
        if (node == null) {
            return;
        }
        boolean last = depth == path.size() - 1;
        Segment segment = path.get(depth);

        if (segment instanceof Field field) {
            if (node instanceof ObjectNode objectNode && objectNode.has(field.name())) {
                if (last) {
                    objectNode.set(field.name(), replacementNode(rule, redactedFields));
                } else {
                    redactPath(objectNode.get(field.name()), path, depth + 1, rule, redactedFields);
                }
            }
        } else if (segment instanceof Index idx) {
            if (node instanceof ArrayNode arrayNode && idx.index() < arrayNode.size()) {
                if (last) {
                    arrayNode.set(idx.index(), replacementNode(rule, redactedFields));
                } else {
                    redactPath(arrayNode.get(idx.index()), path, depth + 1, rule, redactedFields);
                }
            }
        } else if (node instanceof ArrayNode arrayNode) {
            for (int i = 0; i < arrayNode.size(); i++) {
                if (last) {
                    arrayNode.set(i, replacementNode(rule, redactedFields));
                } else {
                    redactPath(arrayNode.get(i), path, depth + 1, rule, redactedFields);
                }
            }
        } else if (node instanceof ObjectNode objectNode) {
            List<String> names = new ArrayList<>();
            objectNode.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if (last) {
                    objectNode.set(name, replacementNode(rule, redactedFields));
                } else {
                    redactPath(objectNode.get(name), path, depth + 1, rule, redactedFields);
                }
            }
        }
    }

    private TextNode replacementNode(RedactionRule rule,
                                     List<RedactionResult.RedactedField> redactedFields) {
        String replacement = generateReplacement(rule);
        redactedFields.add(new RedactionResult.RedactedField(
            rule.jsonPath(),
            rule.fieldType(),
            replacement
        ));
        log.debug("Redacted field at path '{}' with type '{}'", rule.jsonPath(), rule.fieldType());
        return new TextNode(replacement);
    }

    /**
     * Parses a rule path into segments, rejecting anything outside the supported subset.
     */
    private static List<Segment> parseJsonPath(String jsonPath) {
        if (jsonPath == null || jsonPath.isEmpty()) {
            throw unsupported(jsonPath, "path is empty");
        }
        List<Segment> segments = new ArrayList<>();
        int pos = 0;
        int length = jsonPath.length();

        if (jsonPath.charAt(0) == '$') {
            pos = 1;
        } else {
            // Bare dot path such as "customer.email": starts with a field name.
            pos = readName(jsonPath, pos, segments);
        }

        while (pos < length) {
            char c = jsonPath.charAt(pos);
            if (c == '.') {
                pos = readName(jsonPath, pos + 1, segments);
            } else if (c == '[') {
                int close = jsonPath.indexOf(']', pos + 1);
                if (close < 0) {
                    throw unsupported(jsonPath, "unclosed '[' at position " + pos);
                }
                String inner = jsonPath.substring(pos + 1, close);
                if (inner.equals("*")) {
                    segments.add(new Wildcard());
                } else if (!inner.isEmpty() && inner.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
                    try {
                        segments.add(new Index(Integer.parseInt(inner)));
                    } catch (NumberFormatException e) {
                        throw unsupported(jsonPath, "array index '" + inner + "' is too large");
                    }
                } else {
                    throw unsupported(jsonPath, "'[" + inner + "]' is not an array index or [*]");
                }
                pos = close + 1;
            } else {
                throw unsupported(jsonPath, "unexpected '" + c + "' at position " + pos);
            }
        }

        if (segments.isEmpty()) {
            throw unsupported(jsonPath, "path selects the whole document");
        }
        return List.copyOf(segments);
    }

    private static int readName(String jsonPath, int start, List<Segment> segments) {
        int pos = start;
        while (pos < jsonPath.length() && jsonPath.charAt(pos) != '.' && jsonPath.charAt(pos) != '[') {
            char c = jsonPath.charAt(pos);
            if (c == ']' || c == '*' || c == '\'' || c == '"') {
                throw unsupported(jsonPath, "unexpected '" + c + "' at position " + pos);
            }
            pos++;
        }
        if (pos == start) {
            throw unsupported(jsonPath, "empty field name at position " + start);
        }
        segments.add(new Field(jsonPath.substring(start, pos)));
        return pos;
    }

    private static IllegalArgumentException unsupported(String jsonPath, String reason) {
        return new IllegalArgumentException("Unsupported JSONPath '" + jsonPath + "' in redaction rule: "
            + reason + ". Supported: $.field, [n] and [*] segments.");
    }

    private String generateReplacement(RedactionRule rule) {
        return switch (rule.replacementStrategy()) {
            case MASK -> "[REDACTED]";
            case HASH -> "[HASH:" + UUID.randomUUID().toString().substring(0, 8) + "]";
            case TOKEN -> "[TOKEN:" + rule.fieldType().toUpperCase(Locale.ROOT) + "]";
            case EMPTY -> "";
            case FIXED -> rule.fixedReplacement() != null ? rule.fixedReplacement() : "[REDACTED]";
        };
    }

    public record RedactionRule(
        String jsonPath,
        String fieldType,
        ReplacementStrategy replacementStrategy,
        String fixedReplacement
    ) {
        public static RedactionRule of(String jsonPath, String fieldType) {
            return new RedactionRule(jsonPath, fieldType, ReplacementStrategy.MASK, null);
        }

        public static RedactionRule of(String jsonPath, String fieldType, ReplacementStrategy strategy) {
            return new RedactionRule(jsonPath, fieldType, strategy, null);
        }
    }

    public enum ReplacementStrategy {
        MASK,       // Replace with [REDACTED]
        HASH,       // Replace with hashed token
        TOKEN,      // Replace with typed token [TOKEN:TYPE]
        EMPTY,      // Replace with empty string
        FIXED       // Replace with fixed value
    }
}
