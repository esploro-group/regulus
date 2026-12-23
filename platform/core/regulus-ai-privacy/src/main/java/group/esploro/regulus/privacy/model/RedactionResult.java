package group.esploro.regulus.privacy.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Result of a redaction operation, containing the redacted content
 * and metadata about what was redacted.
 *
 * <p>A null {@code redactedFields} or {@code metadata} is treated as empty, and both are kept as
 * unmodifiable copies, so a filter cannot change a result after returning it. {@code metadata}
 * may hold null values; {@code redactedFields} may not hold null elements.
 */
public record RedactionResult(
    String redactedContent,
    List<RedactedField> redactedFields,
    Map<String, Object> metadata
) {

    public RedactionResult {
        redactedFields = redactedFields == null ? List.of() : List.copyOf(redactedFields);
        metadata = metadata == null
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    public static RedactionResult unchanged(String content) {
        return new RedactionResult(content, Collections.emptyList(), Collections.emptyMap());
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean hasRedactions() {
        return !redactedFields.isEmpty();
    }

    public int redactionCount() {
        return redactedFields.size();
    }

    public record RedactedField(
        String path,
        String fieldType,
        String replacementToken
    ) {}

    public static class Builder {
        private String redactedContent;
        private List<RedactedField> redactedFields = Collections.emptyList();
        private Map<String, Object> metadata = Collections.emptyMap();

        public Builder redactedContent(String content) {
            this.redactedContent = content;
            return this;
        }

        public Builder redactedFields(List<RedactedField> fields) {
            this.redactedFields = fields;
            return this;
        }

        public Builder metadata(Map<String, Object> metadata) {
            this.metadata = metadata;
            return this;
        }

        public RedactionResult build() {
            return new RedactionResult(redactedContent, redactedFields, metadata);
        }
    }
}
