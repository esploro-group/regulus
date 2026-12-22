package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class RiskScoringToolTest {
    private final RiskScoringTool tool = new RiskScoringTool();

    private ToolResult score(String currency, Object amount) {
        return tool.handle(Map.of("transactionId", "test-1", "amount", amount, "currency", currency));
    }

    @ParameterizedTest
    @ValueSource(strings = {"senderCountry", "receiverCountry", "paymentType", "isFirstTransaction", "customerSegment"})
    void usesDefaultForNullOptionalArgument(String name) {
        Map<String, Object> arguments = new HashMap<>(Map.of(
                "transactionId", "test-1",
                "amount", 100,
                "currency", "GBP"
        ));
        arguments.put(name, null);

        ToolResult result = tool.handle(arguments);

        assertThat(result.isError()).isFalse();
        var assessment = (Map<?, ?>) result.content().getFirst().data();
        assertThat(assessment.get("score")).isEqualTo(0);
        assertThat(assessment.get("factors")).isEqualTo(List.of());
        var metadata = (Map<?, ?>) assessment.get("metadata");
        assertThat(metadata.get("customerSegment")).isEqualTo("RETAIL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"transactionId", "amount", "currency"})
    void rejectsNullRequiredArgumentLikeMissingArgument(String name) {
        Map<String, Object> arguments = new HashMap<>(Map.of(
                "transactionId", "test-1",
                "amount", 100,
                "currency", "GBP"
        ));
        arguments.remove(name);
        ToolResult missing = tool.handle(arguments);
        arguments.put(name, null);

        ToolResult explicitNull = tool.handle(arguments);

        assertThat(missing).isEqualTo(ToolResult.error("transactionId, amount, and currency are required"));
        assertThat(explicitNull).isEqualTo(missing);
    }

    @ParameterizedTest
    @CsvSource({
            "senderCountry, string",
            "receiverCountry, string",
            "paymentType, string",
            "isFirstTransaction, boolean",
            "customerSegment, string"
    })
    void rejectsWrongOptionalArgumentType(String name, String expectedType) {
        Map<String, Object> arguments = new HashMap<>(Map.of(
                "transactionId", "test-1",
                "amount", 100,
                "currency", "GBP"
        ));
        arguments.put(name, 123);

        ToolResult result = tool.handle(arguments);

        assertThat(result).isEqualTo(ToolResult.error(name + " must be a " + expectedType));
    }

    @Test
    void rejectsInvalidCurrencyCode() {
        ToolResult result = score("XYZ", 10000);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data()).isEqualTo("currency 'XYZ' is not an ISO 4217 code");
    }

    @ParameterizedTest
    @ValueSource(strings = {"KRW", "KWD"})
    void rejectsCurrenciesWithoutARate(String currency) {
        ToolResult result = score(currency, 10000);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data())
                .isEqualTo("no FX rate for " + currency + "; supported: CHF, EUR, GBP, JPY, USD");
    }

    @ParameterizedTest
    @CsvSource({
            "GBP, 5000, 5000, ELEVATED_AMOUNT",
            "GBP, 10000, 10000, HIGH_AMOUNT",
            "GBP, 50000, 50000, VERY_HIGH_AMOUNT",
            "eur, 60000, 51600, VERY_HIGH_AMOUNT",
            "USD, 10000, 7900, ELEVATED_AMOUNT",
            "CHF, 20000, 18000, HIGH_AMOUNT",
            "JPY, 1000000, 5300, ELEVATED_AMOUNT"
    })
    void scoresConvertedAmount(String currency, int amount, double expectedGbp, String code) {
        ToolResult result = score(currency, amount);

        assertThat(result.isError()).isFalse();
        var assessment = (Map<?, ?>) result.content().getFirst().data();
        var metadata = (Map<?, ?>) assessment.get("metadata");
        assertThat(metadata.get("amountGbp")).isEqualTo(expectedGbp);
        var factors = (List<?>) assessment.get("factors");
        assertThat(factors).anyMatch(factor -> code.equals(((Map<?, ?>) factor).get("code")));
    }

    @Test
    void acceptsNumericStringAmount() {
        ToolResult result = score("GBP", "1500.00");

        assertThat(result.isError()).isFalse();

        var assessment = (Map<?, ?>) result.content().getFirst().data();
        var metadata = (Map<?, ?>) assessment.get("metadata");

        assertThat(metadata.get("originalAmount")).isEqualTo(1500.0);
    }

    @Test
    void rejectsInvalidStringAmount() {
        ToolResult result = score("GBP", "lots");

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("amount", "number");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsStringFirstTransactionFlag(boolean firstTransaction) {
        ToolResult result = tool.handle(Map.of(
                "transactionId", "test-1",
                "amount", 1500,
                "currency", "GBP",
                "isFirstTransaction", String.valueOf(firstTransaction)
        ));

        assertThat(result.isError()).isFalse();

        var assessment = (Map<?, ?>) result.content().getFirst().data();
        var factors = (List<?>) assessment.get("factors");

        boolean hasFirstTransactionFactor = factors.stream()
                .anyMatch(factor ->
                        "FIRST_TRANSACTION".equals(((Map<?, ?>) factor).get("code"))
                );

        assertThat(hasFirstTransactionFactor).isEqualTo(firstTransaction);
    }

    @Test
    void rejectsNonStringCurrency() {
        ToolResult result = tool.handle(Map.of(
                "transactionId", "test-1",
                "amount", 1500,
                "currency", 123
        ));

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("currency", "string");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "-Infinity", "1e9999"})
    void rejectsNonFiniteAmounts(String amount) {
        ToolResult result = score("GBP", amount);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("amount", "number");
    }

    static Stream<Object> negativeAmounts() {
        return Stream.of(-1, -0.01, "-50000");
    }

    @ParameterizedTest
    @MethodSource("negativeAmounts")
    void rejectsNegativeAmounts(Object amount) {
        ToolResult result = score("GBP", amount);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("amount", "negative");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 100})
    void acceptsZeroAndPositiveAmounts(int amount) {
        ToolResult result = score("GBP", amount);

        assertThat(result.isError()).isFalse();
        var assessment = (Map<?, ?>) result.content().getFirst().data();
        assertThat(assessment.get("score")).isEqualTo(0);
    }

    @ParameterizedTest
    @CsvSource({
            "senderCountry, ir, HIGH_RISK_SENDER_COUNTRY",
            "receiverCountry, ir, HIGH_RISK_RECEIVER_COUNTRY",
            "senderCountry, im, MEDIUM_RISK_SENDER_COUNTRY",
            "receiverCountry, im, MEDIUM_RISK_RECEIVER_COUNTRY"
    })
    void scoresLowerCaseCountryUnderTurkishDefaultLocale(String name, String country, String code) {
        Locale original = Locale.getDefault();
        try {
            // Under tr-TR, "i".toUpperCase() is the dotted capital I, so "ir" would become "İR" and miss "IR".
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            Map<String, Object> arguments = new HashMap<>(Map.of(
                    "transactionId", "test-1",
                    "amount", 100,
                    "currency", "GBP"
            ));
            arguments.put(name, country);

            ToolResult result = tool.handle(arguments);

            assertThat(result.isError()).isFalse();
            var assessment = (Map<?, ?>) result.content().getFirst().data();
            var factors = (List<?>) assessment.get("factors");
            assertThat(factors).anyMatch(factor -> code.equals(((Map<?, ?>) factor).get("code")));
        } finally {
            Locale.setDefault(original);
        }
    }
}
