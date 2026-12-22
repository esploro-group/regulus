package group.esploro.regulus.agents.mcp.server.prompts;

import group.esploro.regulus.agents.mcp.server.prompts.McpPromptManager.PromptResult;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class McpPromptManagerTest {
    private final McpPromptManager manager = new McpPromptManager();

    @Test
    void nullArgumentsReportMissingText() {
        assertMissingText(null);
    }

    @Test
    void nullRequiredValueReportsMissingText() {
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("text", null);
        assertMissingText(arguments);
    }

    private void assertMissingText(Map<String, Object> arguments) {
        AtomicInteger calls = new AtomicInteger();
        manager.registerPrompt(summarise(), args -> {
            calls.incrementAndGet();
            return PromptResult.success("ok", List.of());
        });

        PromptResult result = manager.executePrompt("summarise", arguments).orElseThrow();

        assertThat(calls.get()).isZero();
        assertThat(result.isError()).isTrue();
        assertThat(result.description()).isEqualTo("Missing required argument: text");
    }

    @Test
    void promptWithoutArgumentsReceivesEmptyMap() {
        manager.registerPrompt(McpPrompt.of("hello", "Hello"), args -> {
            assertThat(args).isEmpty();
            return PromptResult.success("Hello", List.of());
        });

        assertThat(manager.executePrompt("hello", null)).contains(PromptResult.success("Hello", List.of()));
    }

    @Test
    void validArgumentsReturnHandlerResult() {
        manager.registerPrompt(summarise(), args -> PromptResult.success((String) args.get("text"), List.of()));

        assertThat(manager.executePrompt("summarise", Map.of("text", "Example")))
            .contains(PromptResult.success("Example", List.of()));
    }

    private McpPrompt summarise() {
        return McpPrompt.of("summarise", "Summarise", List.of(McpPrompt.PromptArgument.required("text", "Text")));
    }
}
