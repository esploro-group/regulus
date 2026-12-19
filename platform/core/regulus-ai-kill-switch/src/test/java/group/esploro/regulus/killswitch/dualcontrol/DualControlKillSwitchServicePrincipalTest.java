package group.esploro.regulus.killswitch.dualcontrol;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.killswitch.authz.RoleBasedKillSwitchAuthorizer;
import group.esploro.regulus.killswitch.dualcontrol.DualControlKillSwitch.ActionType;
import group.esploro.regulus.killswitch.interceptor.InMemoryKillSwitchStateProvider;
import group.esploro.regulus.killswitch.interceptor.KillSwitchManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Dual control at the {@link DualControlKillSwitch} boundary: service and agent
 * principals can raise a request but cannot approve it, cannot use the emergency
 * bypass, and their request does not stand in for one of the two people (#143).
 */
class DualControlKillSwitchServicePrincipalTest {

    private static final Set<String> ALL_ROLES = Set.of(
            "regulus.killswitch.requester", "regulus.killswitch.approver", "regulus.killswitch.emergency");

    private KillSwitchManager manager;

    @BeforeEach
    void setUp() {
        manager = new KillSwitchManager(mock(ApplicationEventPublisher.class), new InMemoryKillSwitchStateProvider());
    }

    private DualControlKillSwitch dualControl(RoleBasedKillSwitchAuthorizer authorizer) {
        return new DualControlKillSwitch(manager, new DualControlKillSwitch.DualControlConfig(), authorizer);
    }

    private static Identity identity(String id, Principal.PrincipalType type) {
        return new Identity(
                new Principal(id, id, type),
                new Claims("acme", Jurisdiction.UK, Set.of(), ALL_ROLES, Set.of(), Map.of()),
                new Identity.Provenance("test", Instant.now(), null, "https://idp.example"));
    }

    @Test
    void twoHumansStillActivateTheKillSwitch() {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());

        String requestId = ks.requestGlobalActivation(identity("alice", Principal.PrincipalType.HUMAN), "incident", false);
        assertThat(requestId).isNotNull();
        assertThat(manager.getGlobalState().isActive()).isFalse();

        assertThat(ks.approve(requestId, identity("bob", Principal.PrincipalType.HUMAN))).isTrue();
        assertThat(manager.getGlobalState().isActive()).isTrue();
    }

    @Test
    void humanEmergencyBypassStillWorks() {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());

        assertThat(ks.requestGlobalActivation(identity("alice", Principal.PrincipalType.HUMAN), "incident", true))
                .isNull();
        assertThat(manager.getGlobalState().isActive()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void nonHumanApprovalIsRefusedAndAudited(Principal.PrincipalType type) {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());
        String requestId = ks.requestGlobalActivation(identity("alice", Principal.PrincipalType.HUMAN), "incident", false);

        assertThat(ks.approve(requestId, identity("svc-ops", type))).isFalse();

        assertThat(manager.getGlobalState().isActive()).isFalse();
        assertThat(ks.getPendingRequests()).extracting(DualControlKillSwitch.PendingRequest::getApprovals)
                .containsExactly(Set.of("alice"));
        assertThat(ks.getAuditLogForRequest(requestId))
                .anyMatch(e -> e.action() == ActionType.UNAUTHORIZED_APPROVAL && "svc-ops".equals(e.approvers()));
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void nonHumanEmergencyBypassIsRefused(Principal.PrincipalType type) {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());

        assertThat(ks.requestGlobalActivation(identity("svc-ops", type), "incident", true)).isNull();

        assertThat(manager.getGlobalState().isActive()).isFalse();
        assertThat(ks.getPendingRequests()).isEmpty();
        assertThat(ks.getAuditLog()).singleElement()
                .satisfies(e -> {
                    assertThat(e.action()).isEqualTo(ActionType.UNAUTHORIZED_APPROVAL);
                    assertThat(e.executed()).isFalse();
                });
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void nonHumanRequestNeedsTwoHumanApprovals(Principal.PrincipalType type) {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());

        String requestId = ks.requestGlobalActivation(identity("svc-ops", type), "anomaly detected", false);
        assertThat(requestId).isNotNull();
        assertThat(ks.getPendingRequests()).extracting(DualControlKillSwitch.PendingRequest::getApprovals)
                .containsExactly(Set.of());

        // One person is not enough: the service request is not the second pair of eyes.
        assertThat(ks.approve(requestId, identity("alice", Principal.PrincipalType.HUMAN))).isFalse();
        assertThat(manager.getGlobalState().isActive()).isFalse();

        assertThat(ks.approve(requestId, identity("bob", Principal.PrincipalType.HUMAN))).isTrue();
        assertThat(manager.getGlobalState().isActive()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void twoNonHumanPrincipalsCannotCompleteDualControl(Principal.PrincipalType type) {
        var ks = dualControl(new RoleBasedKillSwitchAuthorizer());

        String requestId = ks.requestGlobalActivation(identity("svc-a", type), "anomaly", false);
        assertThat(ks.approve(requestId, identity("svc-b", type))).isFalse();

        assertThat(manager.getGlobalState().isActive()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Principal.PrincipalType.class, names = {"SERVICE", "AGENT"})
    void optInLetsNonHumanPrincipalsApproveAndBypass(Principal.PrincipalType type) {
        var authorizer = new RoleBasedKillSwitchAuthorizer(
                RoleBasedKillSwitchAuthorizer.DEFAULT_REQUESTER_ROLE,
                RoleBasedKillSwitchAuthorizer.DEFAULT_APPROVER_ROLE,
                RoleBasedKillSwitchAuthorizer.DEFAULT_EMERGENCY_ROLE,
                true);
        var ks = dualControl(authorizer);

        String requestId = ks.requestGlobalActivation(identity("svc-a", type), "anomaly", false);
        assertThat(ks.approve(requestId, identity("svc-b", type))).isTrue();
        assertThat(manager.getGlobalState().isActive()).isTrue();

        manager.deactivateGlobal("test");
        assertThat(ks.requestGlobalActivation(identity("svc-a", type), "incident", true)).isNull();
        assertThat(manager.getGlobalState().isActive()).isTrue();
    }
}
