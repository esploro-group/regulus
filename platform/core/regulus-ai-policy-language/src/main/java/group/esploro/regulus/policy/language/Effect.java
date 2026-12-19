package group.esploro.regulus.policy.language;

import java.util.Locale;

/** What a matching policy rule does to a call. */
public enum Effect {

    ALLOW("allow"),
    BLOCK("block"),
    REQUIRE_CONFIRMATION("require_confirmation");

    private final String yamlName;

    Effect(String yamlName) {
        this.yamlName = yamlName;
    }

    /** The spelling used in policy YAML: {@code allow}, {@code block} or {@code require_confirmation}. */
    public String yamlName() {
        return yamlName;
    }

    /** Parses the YAML spelling: {@code allow}, {@code block} or {@code require_confirmation}. */
    public static Effect fromYaml(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (Effect effect : values()) {
            if (effect.yamlName.equals(normalized)) {
                return effect;
            }
        }
        throw new IllegalArgumentException(
                "unknown effect '" + value + "' (expected allow, block or require_confirmation)");
    }
}
