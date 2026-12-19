package group.esploro.regulus.killswitch.authz;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.killswitch.model.KillSwitchState;

/**
 * Decides which Identities are permitted to request, approve, or emergency
 * bypass kill-switch operations. Implementations should be pure — no
 * side-effects, no audit emissions (the surrounding {@code DualControlKillSwitch}
 * handles audit on the boundary).
 */
public interface KillSwitchAuthorizer {

    boolean canRequest(Identity identity, KillSwitchState.Scope scope);

    boolean canApprove(Identity identity, KillSwitchState.Scope scope);

    boolean canEmergencyBypass(Identity identity);

    /**
     * Whether a request raised by this Identity counts as the first of the
     * approvals dual control needs. Defaults to {@code true}, the historical
     * behaviour. {@link RoleBasedKillSwitchAuthorizer} returns {@code false} for
     * service and agent principals, so a request raised by automation still
     * needs the full number of human approvals.
     */
    default boolean requestCountsAsApproval(Identity identity, KillSwitchState.Scope scope) {
        return true;
    }

    /**
     * A human-readable reason for a refusal, used in logs. Defaults to a
     * missing-role message.
     */
    default String refusalReason(Identity identity) {
        return "lacks role";
    }
}
