package group.esploro.regulus.policy.language;

import java.util.Objects;

/**
 * What a matching rule decides.
 *
 * @param effect what happens to the call
 * @param code   stable machine-readable reason recorded in the audit trail; required for
 *               {@code block} and {@code require_confirmation}
 * @param reason human-readable explanation; required for {@code block} and {@code require_confirmation}
 */
public record PolicyOutcome(Effect effect, String code, String reason) {

    public PolicyOutcome {
        Objects.requireNonNull(effect, "effect");
        if (effect != Effect.ALLOW) {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("a " + effect.yamlName() + " outcome requires code");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("a " + effect.yamlName() + " outcome requires reason");
            }
        }
    }
}
