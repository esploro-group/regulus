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
 * <p>Dual control exists to require two <em>people</em>. Approval and the
 * emergency bypass are therefore refused for {@link Principal.PrincipalType#SERVICE}
 * and {@link Principal.PrincipalType#AGENT} principals, even when they carry the
 * approver or emergency role, and a request from such a principal does not count
 * as the first approval. Requesting stays open to them so automation can raise a
 * request for people to approve. Construct with {@code allowServiceApprovers = true}
 * to restore the role-only behaviour.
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

    /**
     * @param allowServiceApprovers if {@code true}, {@code SERVICE} and {@code AGENT}
     *     principals that carry the approver or emergency role may approve and use the
     *     emergency bypass, and their requests count as the first approval. This weakens
     *     dual control from two people to two principals; leave it {@code false} unless
     *     a documented control replaces the second person.
     */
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
        return identity != null && mayActAsPerson(identity) && identity.claims().hasRole(approverRole);
    }

    @Override
    public boolean canEmergencyBypass(Identity identity) {
        return identity != null && mayActAsPerson(identity) && identity.claims().hasRole(emergencyRole);
    }

    @Override
    public boolean requestCountsAsApproval(Identity identity, KillSwitchState.Scope scope) {
        return identity != null && mayActAsPerson(identity);
    }

    @Override
    public String refusalReason(Identity identity) {
        if (identity != null && !mayActAsPerson(identity)) {
            return identity.principal().type() + " principals cannot approve or bypass kill-switch dual control;"
                    + " only HUMAN principals can (allowServiceApprovers is off)";
        }
        return KillSwitchAuthorizer.super.refusalReason(identity);
    }

    private boolean mayActAsPerson(Identity identity) {
        return allowServiceApprovers || identity.principal().type() == Principal.PrincipalType.HUMAN;
    }

    public String requesterRole() { return requesterRole; }
    public String approverRole() { return approverRole; }
    public String emergencyRole() { return emergencyRole; }
    public boolean allowServiceApprovers() { return allowServiceApprovers; }
}
