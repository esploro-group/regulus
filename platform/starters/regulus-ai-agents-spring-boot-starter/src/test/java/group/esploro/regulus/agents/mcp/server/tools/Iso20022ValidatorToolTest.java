package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class Iso20022ValidatorToolTest {

    private final Iso20022ValidatorTool tool =
            new Iso20022ValidatorTool();

    private ToolResult validate(Object strictMode) {
        return tool.handle(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008",
                "strictMode", strictMode
        ));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsBooleanStrictMode(boolean strictMode) {
        ToolResult result = validate(strictMode);

        assertThat(result.isError()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsStringStrictMode(boolean strictMode) {
        ToolResult expected = validate(strictMode);
        ToolResult actual = validate(String.valueOf(strictMode));

        assertThat(actual).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "no", "invalid", "1"})
    void rejectsInvalidStrictMode(String strictMode) {
        ToolResult result = validate(strictMode);

        assertThat(result.isError()).isTrue();
        assertThat(result.content().getFirst().data().toString())
                .contains("strictMode", "boolean");
    }

    @Test
    void defaultsToFalseWhenStrictModeIsMissing() {
        ToolResult result = tool.handle(Map.of(
                "message", "<Document/>",
                "messageType", "pacs.008"
        ));

        assertThat(result).isEqualTo(validate(false));
    }
}