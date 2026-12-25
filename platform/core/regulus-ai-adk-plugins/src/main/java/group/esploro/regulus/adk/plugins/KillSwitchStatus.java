package group.esploro.regulus.adk.plugins;

import java.time.Instant;
import java.util.Objects;

/**
 * Who switched a kill switch on, why, and when: the evidence a reviewer asks for after an
 * incident, not just whether the switch is on.
 *
 * <p>{@code activatedBy}, {@code reason} and {@code activatedAt} are {@code null} when the store
 * does not keep them, or when the switch was saved before the store recorded them.
 *
 * @param scope       the scope the switch applies to
 * @param activatedBy the operator who activated it
 * @param reason      the reason given when it was activated
 * @param activatedAt when it was activated
 */
public record KillSwitchStatus(String scope, String activatedBy, String reason, Instant activatedAt) {

    public KillSwitchStatus {
        Objects.requireNonNull(scope, "scope");
    }
}
