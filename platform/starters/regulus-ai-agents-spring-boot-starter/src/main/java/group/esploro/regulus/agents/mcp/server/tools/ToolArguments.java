package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;

import java.math.BigDecimal;
import java.util.Map;
/**
 * Reads MCP tool arguments and retains the first validation error.
 * Missing and null values are treated alike; callers validate required arguments.
 * Callers must check error() before using the parsed values.
 */
final class ToolArguments {

    private final Map<String, Object> arguments;
    private ToolResult error;

    ToolArguments(Map<String, Object> arguments) {
        this.arguments = arguments;
    }

    String string(String name) {
        return string(name, null);
    }

    String string(String name, String defaultValue) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }

        if (value instanceof String text) {
            return text;
        }

        invalid(name, "string");
        return defaultValue;
    }

    boolean bool(String name, boolean defaultValue) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }

        if (value instanceof Boolean flag) {
            return flag;
        }

        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }

            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
        }

        invalid(name, "boolean");
        return defaultValue;
    }

    Number number(String name) {
        Object value = arguments.get(name);
        if (value == null) {
            return null;
        }

        if (value instanceof Number number
                && Double.isFinite(number.doubleValue())) {
            return number;
        }

        if (value instanceof String text) {
            try {
                BigDecimal number = new BigDecimal(text);

                if (Double.isFinite(number.doubleValue())) {
                    return number;
                }
            } catch (NumberFormatException ignored) {
                // Report invalid input through the tool result.
            }
        }

        invalid(name, "number");
        return null;
    }

    ToolResult error() {
        return error;
    }

    private void invalid(String name, String expectedType) {
        if (error == null) {
            error = ToolResult.error(
                    name + " must be a " + expectedType
            );
        }
    }
}
