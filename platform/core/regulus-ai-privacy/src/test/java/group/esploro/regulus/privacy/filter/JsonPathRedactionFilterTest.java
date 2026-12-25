package group.esploro.regulus.privacy.filter;

import group.esploro.regulus.privacy.model.RedactionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("JsonPath Redaction Filter")
class JsonPathRedactionFilterTest {

    private JsonPathRedactionFilter filter;

    @BeforeEach
    void setUp() {
        List<JsonPathRedactionFilter.RedactionRule> rules = List.of(
            JsonPathRedactionFilter.RedactionRule.of("$.customer.nationalId", "NATIONAL_ID"),
            JsonPathRedactionFilter.RedactionRule.of("$.customer.email", "EMAIL"),
            JsonPathRedactionFilter.RedactionRule.of("$.account.number", "BANK_ACCOUNT"),
            JsonPathRedactionFilter.RedactionRule.of(
                "$.payment.cardNumber",
                "PAYMENT_CARD",
                JsonPathRedactionFilter.ReplacementStrategy.TOKEN
            )
        );
        filter = new JsonPathRedactionFilter(rules);
    }

    @Test
    @DisplayName("should have correct filter name")
    void shouldHaveCorrectName() {
        assertThat(filter.getName()).isEqualTo("jsonpath-redaction");
    }

    @Test
    @DisplayName("should support JSON content types")
    void shouldSupportJsonContentTypes() {
        assertThat(filter.supports("application/json")).isTrue();
        assertThat(filter.supports("application/json; charset=utf-8")).isTrue();
        assertThat(filter.supports("text/plain")).isFalse();
    }

    @Nested
    @DisplayName("simple field redaction")
    class SimpleFieldRedaction {

        @Test
        @DisplayName("should redact top-level nested field")
        void shouldRedactNestedField() {
            String json = """
                {
                    "customer": {
                        "name": "John Doe",
                        "nationalId": "AB123456C"
                    }
                }
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).contains("[REDACTED]");
            assertThat(result.redactedContent()).doesNotContain("AB123456C");
        }

        @Test
        @DisplayName("should redact email field")
        void shouldRedactEmailField() {
            String json = """
                {
                    "customer": {
                        "email": "john@example.com"
                    }
                }
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.hasRedactions()).isTrue();
            assertThat(result.redactedContent()).doesNotContain("john@example.com");
        }
    }

    @Nested
    @DisplayName("replacement strategies")
    class ReplacementStrategies {

        @Test
        @DisplayName("should use MASK strategy by default")
        void shouldUseMaskByDefault() {
            String json = """
                {"customer": {"nationalId": "AB123456C"}}
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.redactedContent()).contains("[REDACTED]");
        }

        @Test
        @DisplayName("should use TOKEN strategy when configured")
        void shouldUseTokenStrategy() {
            String json = """
                {"payment": {"cardNumber": "4111111111111111"}}
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.redactedContent()).contains("[TOKEN:PAYMENT_CARD]");
        }

        @Test
        @DisplayName("should upper-case the token independent of the JVM default locale")
        void shouldUseTokenStrategyUnderTurkishLocale() {
            Locale previous = Locale.getDefault();
            Locale.setDefault(new Locale("tr", "TR"));
            try {
                JsonPathRedactionFilter turkish = new JsonPathRedactionFilter(List.of(
                    JsonPathRedactionFilter.RedactionRule.of(
                        "$.user.email",
                        "email",
                        JsonPathRedactionFilter.ReplacementStrategy.TOKEN
                    )
                ));
                String json = """
                    {"user": {"email": "a@example.com"}}
                    """;

                RedactionResult result = turkish.redact(json);

                assertThat(result.redactedContent()).contains("[TOKEN:EMAIL]");
                assertThat(result.redactedContent()).doesNotContain("EMAİL");
            } finally {
                Locale.setDefault(previous);
            }
        }
    }

    @Nested
    @DisplayName("multiple fields")
    class MultipleFields {

        @Test
        @DisplayName("should redact multiple fields in same object")
        void shouldRedactMultipleFields() {
            String json = """
                {
                    "customer": {
                        "name": "John Doe",
                        "nationalId": "AB123456C",
                        "email": "john@example.com"
                    }
                }
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.redactionCount()).isEqualTo(2);
            assertThat(result.redactedContent()).doesNotContain("AB123456C");
            assertThat(result.redactedContent()).doesNotContain("john@example.com");
            assertThat(result.redactedContent()).contains("John Doe"); // Name not redacted
        }

        @Test
        @DisplayName("should redact fields across different objects")
        void shouldRedactAcrossObjects() {
            String json = """
                {
                    "customer": {"nationalId": "AB123456C"},
                    "account": {"number": "12345678"}
                }
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.redactionCount()).isEqualTo(2);
        }
    }

    @Nested
    @DisplayName("edge cases")
    class EdgeCases {

        @Test
        @DisplayName("should handle missing fields gracefully")
        void shouldHandleMissingFields() {
            String json = """
                {"customer": {"name": "John"}}
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.hasRedactions()).isFalse();
            assertThat(result.redactedContent()).contains("John");
        }

        @Test
        @DisplayName("should return unchanged for invalid JSON")
        void shouldHandleInvalidJson() {
            String invalidJson = "not a valid json";

            RedactionResult result = filter.redact(invalidJson);

            assertThat(result.hasRedactions()).isFalse();
            assertThat(result.redactedContent()).isEqualTo(invalidJson);
        }

        @Test
        @DisplayName("should handle null content")
        void shouldHandleNull() {
            RedactionResult result = filter.redact(null);

            assertThat(result.hasRedactions()).isFalse();
        }

        @Test
        @DisplayName("should handle empty JSON")
        void shouldHandleEmptyJson() {
            RedactionResult result = filter.redact("{}");

            assertThat(result.hasRedactions()).isFalse();
        }
    }

    @Nested
    @DisplayName("metadata tracking")
    class MetadataTracking {

        @Test
        @DisplayName("should track redacted field paths")
        void shouldTrackRedactedPaths() {
            String json = """
                {"customer": {"nationalId": "AB123456C"}}
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.redactedFields()).hasSize(1);
            assertThat(result.redactedFields().get(0).path()).isEqualTo("$.customer.nationalId");
            assertThat(result.redactedFields().get(0).fieldType()).isEqualTo("NATIONAL_ID");
        }

        @Test
        @DisplayName("should include content length metadata")
        void shouldIncludeMetadata() {
            String json = """
                {"customer": {"nationalId": "AB123456C"}}
                """;

            RedactionResult result = filter.redact(json);

            assertThat(result.metadata()).containsKey("originalLength");
            assertThat(result.metadata()).containsKey("redactedLength");
            assertThat(result.metadata()).containsKey("rulesApplied");
        }
    }

    @Nested
    @DisplayName("array segments")
    class ArraySegments {

        private JsonPathRedactionFilter filterFor(String... paths) {
            return new JsonPathRedactionFilter(java.util.Arrays.stream(paths)
                .map(p -> JsonPathRedactionFilter.RedactionRule.of(p, "NATIONAL_ID"))
                .toList());
        }

        private static final String USERS = """
            {"users": [
                {"name": "Ann", "ssn": "111-11-1111"},
                {"name": "Bob", "ssn": "222-22-2222"},
                {"name": "Cy"}
            ]}
            """;

        @Test
        @DisplayName("should redact a field inside one array element by index")
        void shouldRedactByIndex() {
            RedactionResult result = filterFor("$.users[0].ssn").redact(USERS);

            assertThat(result.redactionCount()).isEqualTo(1);
            assertThat(result.redactedContent())
                .doesNotContain("111-11-1111")
                .contains("222-22-2222")
                .contains("Ann");
        }

        @Test
        @DisplayName("should redact a field in every array element with [*]")
        void shouldRedactWithWildcard() {
            RedactionResult result = filterFor("$.users[*].ssn").redact(USERS);

            assertThat(result.redactionCount()).isEqualTo(2);
            assertThat(result.redactedContent())
                .doesNotContain("111-11-1111")
                .doesNotContain("222-22-2222")
                .contains("Ann").contains("Bob").contains("Cy");
            assertThat(result.redactedFields())
                .allSatisfy(f -> assertThat(f.path()).isEqualTo("$.users[*].ssn"));
        }

        @Test
        @DisplayName("should redact whole array elements addressed by index or [*]")
        void shouldRedactArrayElements() {
            String json = """
                {"customer": {"phones": ["0700 000001", "0700 000002"]}}
                """;

            RedactionResult byIndex = filterFor("$.customer.phones[1]").redact(json);
            assertThat(byIndex.redactionCount()).isEqualTo(1);
            assertThat(byIndex.redactedContent()).contains("0700 000001").doesNotContain("0700 000002");

            RedactionResult all = filterFor("$.customer.phones[*]").redact(json);
            assertThat(all.redactionCount()).isEqualTo(2);
            assertThat(all.redactedContent()).doesNotContain("0700 0000");
        }

        @Test
        @DisplayName("should redact through nested arrays of objects")
        void shouldRedactNestedArrays() {
            String json = """
                {"accounts": [
                    {"holders": [{"iban": "GB00AAAA1"}, {"iban": "GB00AAAA2"}]},
                    {"holders": [{"iban": "GB00AAAA3"}]},
                    {"holders": []}
                ],
                 "matrix": [[{"card": "4111"}, {"card": "4222"}], [{"card": "4333"}]]}
                """;

            RedactionResult result = filterFor(
                "$.accounts[*].holders[*].iban",
                "$.matrix[*][0].card"
            ).redact(json);

            assertThat(result.redactionCount()).isEqualTo(5);
            assertThat(result.redactedContent())
                .doesNotContain("GB00AAAA")
                .doesNotContain("4111")
                .contains("4222")
                .doesNotContain("4333");
        }

        @Test
        @DisplayName("should apply [*] to every member value of an object")
        void shouldApplyWildcardToObjectMembers() {
            RedactionResult result = filterFor("$.contacts[*].email").redact("""
                {"contacts": {"home": {"email": "a@example.com"}, "work": {"email": "b@example.com"}}}
                """);

            assertThat(result.redactionCount()).isEqualTo(2);
            assertThat(result.redactedContent()).doesNotContain("@example.com");
        }

        @Test
        @DisplayName("should redact nothing and not fail when array paths do not match")
        void shouldIgnoreMissingArrayPaths() {
            RedactionResult result = filterFor(
                "$.users[7].ssn",
                "$.users[*].passport",
                "$.missing[*].ssn",
                "$.users[0].name[0]",
                "$.users.ssn"
            ).redact(USERS);

            assertThat(result.hasRedactions()).isFalse();
            assertThat(result.redactedContent()).contains("111-11-1111").contains("222-22-2222");
        }

        @Test
        @DisplayName("should keep dot paths without the $ prefix working")
        void shouldKeepBareDotPaths() {
            RedactionResult result = filterFor("customer.nationalId").redact("""
                {"customer": {"nationalId": "AB123456C"}}
                """);

            assertThat(result.redactionCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("should reject paths it cannot parse at construction")
        void shouldRejectMalformedPaths() {
            for (String bad : List.of(
                "", "$", "$.", "$.users[", "$.users[]", "$.users[-1].ssn", "$.users[0", "$.users]",
                "$..ssn", "$.users[?(@.ssn)].ssn", "$.users[0:2].ssn", "$.users[0,1].ssn",
                "$.users['ssn']", "$.users.*", "$.a..b", "$.a.", "$.users[x].ssn", "$.users[0]ssn"
            )) {
                assertThatThrownBy(() -> filterFor(bad))
                    .as("path %s", bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("JSONPath");
            }
            assertThatThrownBy(() -> new JsonPathRedactionFilter(List.of(
                new JsonPathRedactionFilter.RedactionRule(null, "X",
                    JsonPathRedactionFilter.ReplacementStrategy.MASK, null))))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
