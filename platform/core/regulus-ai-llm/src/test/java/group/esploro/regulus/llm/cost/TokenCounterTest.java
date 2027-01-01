package group.esploro.regulus.llm.cost;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenCounterTest {

    private final TokenCounter counter = new TokenCounter();

    @Test
    void countsOrdinaryText() {
        assertThat(counter.countTokens("hello world", "gpt-4o")).isPositive();
    }

    @Test
    void countsSpecialTokenStringsAsOrdinaryText() {
        String text = "hello <|endoftext|> world";

        assertThat(counter.countTokens(text, "gpt-4o")).isPositive();
        assertThat(counter.countChatTokens(List.of(text), "gpt-4o")).isPositive();
    }

    @Test
    void countsChatMessagesContainingSpecialTokens() {
        assertThat(counter.countChatTokens(
                List.of("hello", "please explain <|endoftext|> and <|im_start|>"), "gpt-4o"))
                .isPositive();
    }

    @Test
    void keepsNullAndEmptyHandling() {
        assertThat(counter.countTokens(null, "gpt-4o")).isZero();
        assertThat(counter.countTokens("", "gpt-4o")).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {-400, -1})
    void rejectsNegativeCompletionLengths(int length) {
        assertThatThrownBy(() -> counter.estimate("hello", "gpt-4o", length))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("estimatedCompletionLength must not be negative: " + length);
    }

    @Test
    void estimatesOnlyPromptTokensForZeroCompletionLength() {
        var estimate = counter.estimate("hello", "gpt-4o", 0);

        assertThat(estimate.estimatedCompletionTokens()).isZero();
        assertThat(estimate.totalTokens()).isEqualTo(estimate.promptTokens());
    }

    @Test
    void addsEstimatedCompletionTokensToPromptTokens() {
        var estimate = counter.estimate("hello", "gpt-4o", 400);

        assertThat(estimate.estimatedCompletionTokens()).isEqualTo(100);
        assertThat(estimate.totalTokens()).isEqualTo(estimate.promptTokens() + 100);
    }
}
