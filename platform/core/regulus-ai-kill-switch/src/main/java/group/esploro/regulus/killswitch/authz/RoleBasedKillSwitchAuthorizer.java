package group.esploro.regulus.killswitch.authz;

import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.killswitch.model.KillSwitchState;

import java.util.Objects;

/**
 * Default {@link KillSwitchAuthorizer}. Permits an Identity to request,
 * approve, or emergency-bypass when its {@code Claims.roles()} contain the
 * configured role name. Role names default to the canonical
 * {@code regulus.killswitch.*} set and are overridable per tenant.
 *
 * <p>Approval and emergency bypass require a {@link Principal.PrincipalType#HUMAN}
 * principal unless {@code allowServiceApprovers} is explicitly enabled: a
 * service or agent identity that happens to carry the approver role (for
 * example through a mis-issued workload token) cannot satisfy dual control on
 * its own. Requesting is not restricted, so automation can still raise a
 * kill-switch request for a human to approve.
 */
public final class RoleBasedKillSwitchAuthorizer implements KillSwitchAuthorizer {

    public static final String DEFAULT_REQUESTER_ROLE = "regulus.killswitch.requester";
    public static final String DEFAULT_APPROVER_ROLE = "regulus.killswitch.approver";
    public static final String DEFAULT_EMERGENCY_ROLE = "regulus.killswitch.emergency";

    private final String requesterRole;
    private final String approverRole;
    private final String emergencyRole;
    private final boolean allowServiceApprovers;

    public RoleBasedKillSwitchAuthorizer() {
        this(DEFAULT_REQUESTER_ROLE, DEFAULT_APPROVER_ROLE, DEFAULT_EMERGENCY_ROLE, false);
    }

    public RoleBasedKillSwitchAuthorizer(String requesterRole, String approverRole, String emergencyRole) {
        this(requesterRole, approverRole, emergencyRole, false);
    }

    public RoleBasedKillSwitchAuthorizer(String requesterRole, String approverRole, String emergencyRole,
                                         boolean allowServiceApprovers) {
        this.requesterRole = Objects.requireNonNull(requesterRole, "requesterRole");
        this.approverRole = Objects.requireNonNull(approverRole, "approverRole");
        this.emergencyRole = Objects.requireNonNull(emergencyRole, "emergencyRole");
        this.allowServiceApprovers = allowServiceApprovers;
    }

    @Override
    public boolean canRequest(Identity identity, KillSwitchState.Scope scope) {
        return identity != null && identity.claims().hasRole(requesterRole);
    }

    @Override
    public boolean canApprove(Identity identity, KillSwitchState.Scope scope) {
        return identity != null
                && identity.claims().hasRole(approverRole)
                && canExerciseHumanControl(identity);
    }

    @Override
    public boolean canEmergencyBypass(Identity identity) {
        return identity != null
                && identity.claims().hasRole(emergencyRole)
                && canExerciseHumanControl(identity);
    }

    private boolean canExerciseHumanControl(Identity identity) {
        return allowServiceApprovers || identity.principal().type() == Principal.PrincipalType.HUMAN;
    }

    public String requesterRole() { return requesterRole; }
    public String approverRole() { return approverRole; }
    public String emergencyRole() { return emergencyRole; }
    public boolean allowsServiceApprovers() { return allowServiceApprovers; }
}
