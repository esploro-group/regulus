package group.esploro.regulus.llm.cost;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
}
