package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RiskScoringToolTest {
    private final RiskScoringTool tool = new RiskScoringTool();

    private ToolResult score(String currency, int amount) {
        return tool.handle(Map.of("transactionId", "test-1", "amount", amount, "currency", currency));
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
}
