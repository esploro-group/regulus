package group.esploro.regulus.privacy.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Redaction Result")
class RedactionResultTest {

    private static final RedactionResult.RedactedField EMAIL =
        new RedactionResult.RedactedField("$.email", "EMAIL", "[EMAIL]");

    @Test
    @DisplayName("treats a null list and a null map as empty")
    void nullListAndMapBecomeEmpty() {
        RedactionResult fromConstructor = new RedactionResult("x", null, null);
        RedactionResult fromBuilder = RedactionResult.builder()
            .redactedContent("x")
            .redactedFields(null)
            .metadata(null)
            .build();

        for (RedactionResult result : List.of(fromConstructor, fromBuilder)) {
            assertThat(result.redactedFields()).isEmpty();
            assertThat(result.metadata()).isEmpty();
            assertThat(result.hasRedactions()).isFalse();
            assertThat(result.redactionCount()).isZero();
        }
    }

    @Test
    @DisplayName("is not changed by later changes to the list or map passed in")
    void keepsCopiesOfTheCollectionsPassedIn() {
        List<RedactionResult.RedactedField> fields = new ArrayList<>(List.of(EMAIL));
        Map<String, Object> metadata = new HashMap<>(Map.of("filter", "pii"));

        RedactionResult result = RedactionResult.builder()
            .redactedContent("[EMAIL]")
            .redactedFields(fields)
            .metadata(metadata)
            .build();
        fields.clear();
        metadata.put("added", "later");

        assertThat(result.redactedFields()).containsExactly(EMAIL);
        assertThat(result.redactionCount()).isEqualTo(1);
        assertThat(result.metadata()).containsOnlyKeys("filter");
    }

    @Test
    @DisplayName("returns unmodifiable collections")
    void collectionsAreUnmodifiable() {
        RedactionResult result = new RedactionResult("[EMAIL]",
            new ArrayList<>(List.of(EMAIL)), new HashMap<>(Map.of("filter", "pii")));

        assertThatThrownBy(() -> result.redactedFields().clear())
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.metadata().put("other", "value"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("accepts metadata with a null value")
    void acceptsNullMetadataValues() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("reason", null);

        RedactionResult result = new RedactionResult("[EMAIL]", List.of(EMAIL), metadata);

        assertThat(result.metadata()).containsEntry("reason", null);
    }

    @Test
    @DisplayName("unchanged keeps the content and has no redactions")
    void unchangedKeepsContent() {
        RedactionResult result = RedactionResult.unchanged("abc");

        assertThat(result.redactedContent()).isEqualTo("abc");
        assertThat(result.hasRedactions()).isFalse();
        assertThat(result.redactionCount()).isZero();
        assertThat(result.metadata()).isEmpty();
    }
}
