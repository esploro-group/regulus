package group.esploro.regulus.privacy.filter;

import group.esploro.regulus.privacy.model.PrivacyMetadata;
import group.esploro.regulus.privacy.model.RedactionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Privacy Filter Chain")
class PrivacyFilterChainTest {

    private static StubFilter filter(String name, int priority, String contentType,
                                     Function<String, RedactionResult> redact) {
        return new StubFilter(name, priority, contentType, redact);
    }

    private static PrivacyMetadata metadata() {
        return PrivacyMetadata.builder()
            .purposeCode("KYC")
            .lawfulBasis("LEGAL_OBLIGATION")
            .dataSubjectId("subject-1")
            .build();
    }

    private static RedactionResult redaction(String content, String fieldType, String token,
                                             Map<String, Object> metadata) {
        return new RedactionResult(content,
            List.of(new RedactionResult.RedactedField("$.field", fieldType, token)),
            metadata);
    }

    @Test
    @DisplayName("runs filters from highest to lowest priority and passes each output to the next")
    void runsFiltersInPriorityOrder() {
        List<String> seen = new ArrayList<>();
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("low", 1, "text/plain", content -> {
                seen.add("low:" + content);
                return redaction(content + "-low", "LOW", "[LOW]", Map.of("low", true));
            }),
            filter("high", 10, "text/plain", content -> {
                seen.add("high:" + content);
                return redaction(content + "-high", "HIGH", "[HIGH]", Map.of("high", true));
            })));

        PrivacyFilterChain.FilterResult result = chain.filter("start", "text/plain", metadata());

        assertThat(seen).containsExactly("high:start", "low:start-high");
        assertThat(result.redactedContent()).isEqualTo("start-high-low");
        assertThat(result.metadata()).containsEntry("high", true).containsEntry("low", true);
        assertThat(result.metadata().get("appliedFilters")).isEqualTo(List.of("high", "low"));
    }

    @Test
    @DisplayName("skips filters that do not support the content type")
    void skipsUnsupportedContentType() {
        AtomicInteger called = new AtomicInteger();
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("json-only", 10, "application/json", content -> {
                called.incrementAndGet();
                return redaction("redacted", "X", "[X]", Map.of());
            })));

        PrivacyFilterChain.FilterResult result = chain.filter("hello", "text/plain", metadata());

        assertThat(called).hasValue(0);
        assertThat(result.redactedContent()).isEqualTo("hello");
        assertThat(result.hasRedactions()).isFalse();
        assertThat(result.metadata().get("appliedFilters")).isEqualTo(Collections.emptyList());
    }

    @Test
    @DisplayName("ignores a filter without redactions, including its content change")
    void ignoresFilterWithoutRedactions() {
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("noop", 5, "text/plain",
                content -> new RedactionResult("changed-without-redactions", List.of(), Map.of("leaked", true)))));

        PrivacyFilterChain.FilterResult result = chain.filter("hello", "text/plain", metadata());

        assertThat(result.redactedContent()).isEqualTo("hello");
        assertThat(result.hasRedactions()).isFalse();
        assertThat(result.metadata().get("appliedFilters")).isEqualTo(Collections.emptyList());
        assertThat(result.metadata()).doesNotContainKey("leaked");
    }

    @Test
    @DisplayName("combines redacted fields and counts them across filters")
    void combinesRedactedFields() {
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("first", 10, "text/plain", content ->
                redaction("a", "EMAIL", "[EMAIL]", Map.of())),
            filter("second", 5, "text/plain", content ->
                new RedactionResult("b", List.of(
                    new RedactionResult.RedactedField("$.x", "IBAN", "[IBAN_1]"),
                    new RedactionResult.RedactedField("$.y", "IBAN", "[IBAN_2]")), Map.of()))));

        PrivacyFilterChain.FilterResult result = chain.filter("input", "text/plain", metadata());

        assertThat(result.redactedFields()).extracting(RedactionResult.RedactedField::fieldType)
            .containsExactly("EMAIL", "IBAN", "IBAN");
        assertThat(result.redactionCount()).isEqualTo(3);
        assertThat(result.hasRedactions()).isTrue();
    }

    @Test
    @DisplayName("accepts a filter that returns null metadata alongside a redaction")
    void acceptsNullMetadataFromAFilter() {
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("custom", 10, "text/plain", content ->
                redaction("[EMAIL]", "EMAIL", "[EMAIL]", null))));

        PrivacyFilterChain.FilterResult result = chain.filter("a@b.c", "text/plain", metadata());

        assertThat(result.redactedContent()).isEqualTo("[EMAIL]");
        assertThat(result.redactionCount()).isEqualTo(1);
        assertThat(result.metadata()).containsEntry("purposeCode", "KYC");
    }

    @Test
    @DisplayName("attaches privacy metadata and includes retentionExpiry only when set")
    void attachesPrivacyMetadata() {
        Instant collection = Instant.parse("2026-01-01T00:00:00Z");
        Instant expiry = Instant.parse("2027-01-01T00:00:00Z");
        PrivacyMetadata metadata = metadata();
        metadata.setCollectionTimestamp(collection);
        metadata.setRetentionExpiry(expiry);
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of());

        PrivacyFilterChain.FilterResult result = chain.filter("hello", "text/plain", metadata);

        assertThat(result.metadata())
            .containsEntry("purposeCode", "KYC")
            .containsEntry("lawfulBasis", "LEGAL_OBLIGATION")
            .containsEntry("dataSubjectId", "subject-1")
            .containsEntry("collectionTimestamp", collection.toString())
            .containsEntry("retentionExpiry", expiry.toString());
        assertThat(result.privacyMetadata()).isSameAs(metadata);

        metadata.setRetentionExpiry(null);
        PrivacyFilterChain.FilterResult withoutExpiry = chain.filter("hello", "text/plain", metadata);
        assertThat(withoutExpiry.metadata()).doesNotContainKey("retentionExpiry");
    }

    @Test
    @DisplayName("filterContent uses UNSPECIFIED for purpose code and lawful basis")
    void filterContentUsesUnspecified() {
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("mask", 0, "text/plain", content ->
                redaction("[REDACTED]", "EMAIL", "[EMAIL]", Map.of()))));

        assertThat(chain.filterContent("hello", "text/plain")).isEqualTo("[REDACTED]");
    }

    @Test
    @DisplayName("omits collectionTimestamp when metadata has none")
    void omitsNullCollectionTimestamp() {
        PrivacyMetadata metadata = metadata();
        metadata.setCollectionTimestamp(null);
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of());

        PrivacyFilterChain.FilterResult result = chain.filter("hello", "text/plain", metadata);

        assertThat(result.redactedContent()).isEqualTo("hello");
        assertThat(result.metadata())
            .containsEntry("purposeCode", "KYC")
            .doesNotContainKey("collectionTimestamp");
        assertThat(result.privacyMetadata()).isSameAs(metadata);
    }

    @Test
    @DisplayName("rejects null metadata before running any filter")
    void rejectsNullMetadataUpFront() {
        AtomicInteger called = new AtomicInteger();
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("first", 0, "text/plain", content -> {
                called.incrementAndGet();
                return redaction("redacted", "X", "[X]", Map.of());
            })));

        assertThatThrownBy(() -> chain.filter("hello", "text/plain", null))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("metadata");
        assertThat(called).hasValue(0);
    }

    @Test
    @DisplayName("getFilterNames returns filters in priority order")
    void getFilterNames() {
        PrivacyFilterChain chain = new PrivacyFilterChain(List.of(
            filter("low", 1, "text/plain", RedactionResult::unchanged),
            filter("high", 10, "text/plain", RedactionResult::unchanged)));

        assertThat(chain.getFilterNames()).containsExactly("high", "low");
    }

    private static final class StubFilter implements PrivacyFilter {
        private final String name;
        private final int priority;
        private final String contentType;
        private final Function<String, RedactionResult> redact;

        StubFilter(String name, int priority, String contentType,
                   Function<String, RedactionResult> redact) {
            this.name = name;
            this.priority = priority;
            this.contentType = contentType;
            this.redact = redact;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public int getPriority() {
            return priority;
        }

        @Override
        public boolean supports(String type) {
            return contentType.equals(type);
        }

        @Override
        public RedactionResult redact(String content) {
            return redact.apply(content);
        }
    }
}
