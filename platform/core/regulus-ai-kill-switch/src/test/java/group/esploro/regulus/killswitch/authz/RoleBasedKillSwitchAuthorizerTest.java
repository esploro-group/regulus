package group.esploro.regulus.killswitch.authz;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.killswitch.model.KillSwitchState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RoleBasedKillSwitchAuthorizerTest {

    private static final Set<String> ALL_ROLES = Set.of(
            "regulus.killswitch.requester", "regulus.killswitch.approver", "regulus.killswitch.emergency");

    private Identity identityWithRoles(Set<String> roles) {
        return identity(Principal.PrincipalType.HUMAN, roles);
    }

    private Identity identity(Principal.PrincipalType type, Set<String> roles) {
        return new Identity(
                new Principal("u-1", "Alice", type),
                new Claims("acme", Jurisdiction.UK, Set.of(), roles, Set.of(), Map.of()),
                new Identity.Provenance("oidc", Instant.now(), null, "https://idp.example"));
    }

    @Test
    void canRequestRequiresRequesterRole() {
        var authz = new RoleBasedKillSwitchAuthorizer();
        var with = identityWithRoles(Set.of("regulus.killswitch.requester"));
        var without = identityWithRoles(Set.of("agent-operator"));

        assertThat(authz.canRequest(with, KillSwitchState.Scope.GLOBAL)).isTrue();
        assertThat(authz.canRequest(without, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.canRequest(null, KillSwitchState.Scope.GLOBAL)).isFalse();
    }

    @Test
    void canApproveAndEmergencyBypassUseTheirOwnRoles() {
        var authz = new RoleBasedKillSwitchAuthorizer();
        var approver = identityWithRoles(Set.of("regulus.killswitch.approver"));
        var emergency = identityWithRoles(Set.of("regulus.killswitch.emergency"));
        var neither = identityWithRoles(Set.of("regulus.killswitch.requester"));

        assertThat(authz.canApprove(approver, KillSwitchState.Scope.GLOBAL)).isTrue();
        assertThat(authz.canApprove(neither, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.canEmergencyBypass(emergency)).isTrue();
        assertThat(authz.canEmergencyBypass(neither)).isFalse();
    }

    @Test
    void customRoleNamesAreUsed() {
        var authz = new RoleBasedKillSwitchAuthorizer("ops.request", "ops.approve", "ops.911");
        var requester = identityWithRoles(Set.of("ops.request"));

        assertThat(authz.canRequest(requester, KillSwitchState.Scope.GLOBAL)).isTrue();
        // Canonical role should NOT work under custom config
        var canonical = identityWithRoles(Set.of("regulus.killswitch.requester"));
        assertThat(authz.canRequest(canonical, KillSwitchState.Scope.GLOBAL)).isFalse();
    }

    // Dual control requires two people (#143): service and agent principals may
    // request, but not approve or bypass, unless allowServiceApprovers is set.

    @ParameterizedTest
    @EnumSource(Principal.PrincipalType.class)
    void everyPrincipalTypeWithTheRoleCanRequest(Principal.PrincipalType type) {
        var off = new RoleBasedKillSwitchAuthorizer();
        var on = optedIn();
        var caller = identity(type, ALL_ROLES);

        assertThat(off.canRequest(caller, KillSwitchState.Scope.GLOBAL)).isTrue();
        assertThat(on.canRequest(caller, KillSwitchState.Scope.GLOBAL)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void nonHumanPrincipalsCannotApproveOrBypassByDefault(Principal.PrincipalType type) {
        var authz = new RoleBasedKillSwitchAuthorizer();
        var caller = identity(type, ALL_ROLES);

        assertThat(authz.allowServiceApprovers()).isFalse();
        assertThat(authz.canApprove(caller, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.canApprove(caller, KillSwitchState.Scope.AGENT)).isFalse();
        assertThat(authz.canEmergencyBypass(caller)).isFalse();
        assertThat(authz.requestCountsAsApproval(caller, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.refusalReason(caller))
                .contains(type.name()).contains("only HUMAN principals");
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void nonHumanPrincipalsCanApproveAndBypassWhenOptedIn(Principal.PrincipalType type) {
        var authz = optedIn();
        var caller = identity(type, ALL_ROLES);

        assertThat(authz.allowServiceApprovers()).isTrue();
        assertThat(authz.canApprove(caller, KillSwitchState.Scope.GLOBAL)).isTrue();
        assertThat(authz.canEmergencyBypass(caller)).isTrue();
        assertThat(authz.requestCountsAsApproval(caller, KillSwitchState.Scope.GLOBAL)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void optInStillNeedsTheRole(Principal.PrincipalType type) {
        var authz = optedIn();
        var caller = identity(type, Set.of("regulus.killswitch.requester"));

        assertThat(authz.canApprove(caller, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.canEmergencyBypass(caller)).isFalse();
    }

    @Test
    void humanPrincipalsApproveAndBypassWithOrWithoutTheOptIn() {
        var human = identity(Principal.PrincipalType.HUMAN, ALL_ROLES);
        for (var authz : new RoleBasedKillSwitchAuthorizer[] {new RoleBasedKillSwitchAuthorizer(), optedIn()}) {
            assertThat(authz.canApprove(human, KillSwitchState.Scope.GLOBAL)).isTrue();
            assertThat(authz.canEmergencyBypass(human)).isTrue();
            assertThat(authz.requestCountsAsApproval(human, KillSwitchState.Scope.GLOBAL)).isTrue();
        }
    }

    @Test
    void customRoleConstructorKeepsTheHumanOnlyDefault() {
        var authz = new RoleBasedKillSwitchAuthorizer("ops.request", "ops.approve", "ops.911");
        var service = identity(Principal.PrincipalType.SERVICE, Set.of("ops.approve", "ops.911"));

        assertThat(authz.canApprove(service, KillSwitchState.Scope.GLOBAL)).isFalse();
        assertThat(authz.canEmergencyBypass(service)).isFalse();
    }

    private static RoleBasedKillSwitchAuthorizer optedIn() {
        return new RoleBasedKillSwitchAuthorizer(
                RoleBasedKillSwitchAuthorizer.DEFAULT_REQUESTER_ROLE,
                RoleBasedKillSwitchAuthorizer.DEFAULT_APPROVER_ROLE,
                RoleBasedKillSwitchAuthorizer.DEFAULT_EMERGENCY_ROLE,
                true);
    }
}
