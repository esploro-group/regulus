package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.identity.Claims;
import group.esploro.regulus.identity.Identity;
import group.esploro.regulus.identity.IdentityHolder;
import group.esploro.regulus.identity.Jurisdiction;
import group.esploro.regulus.identity.Principal;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AuditTrailIdentityTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    @AfterEach
    void clearIdentity() {
        IdentityHolder.clear();
    }

    private static Identity identityFrom(String adapterId) {
        return new Identity(
                new Principal("svc-1", "svc-1", Principal.PrincipalType.SERVICE),
                new Claims("acme", Jurisdiction.EU, Set.of(), Set.of(), Set.of(), Map.of()),
                new Identity.Provenance(adapterId, NOW, null, null));
    }

    @Test
    void auditEventsRecordWhichAdapterAuthenticatedTheCaller() {
        List<Map<String, Object>> emitted = new ArrayList<>();
        AuditTrail trail = new AuditTrail(emitted::add, new HashChainAuditChain(),
                Clock.fixed(NOW, ZoneOffset.UTC));

        IdentityHolder.withIdentity(identityFrom("mtls"), () -> trail.recordAction(
                null, AuditEvent.EventType.TOOL_EXECUTION, "tool.call", "payments.transfer",
                AuditEvent.Outcome.SUCCESS, "ok", Map.of()));

        assertThat(emitted).hasSize(1);
        @SuppressWarnings("unchecked")
        Map<String, String> metadata = (Map<String, String>) emitted.get(0).get("metadata");
        assertThat(metadata)
                .containsEntry("identity_adapter", "mtls")
                .containsEntry("principal_type", "SERVICE");
    }

    @Test
    void auditEventsOmitIdentityMetadataWhenNoIdentityIsBound() {
        List<Map<String, Object>> emitted = new ArrayList<>();
        AuditTrail trail = new AuditTrail(emitted::add, new HashChainAuditChain(),
                Clock.fixed(NOW, ZoneOffset.UTC));

        trail.recordAction(null, AuditEvent.EventType.TOOL_EXECUTION, "tool.call", "model",
                AuditEvent.Outcome.SUCCESS, "ok", Map.of());

        @SuppressWarnings("unchecked")
        Map<String, String> metadata = (Map<String, String>) emitted.get(0).get("metadata");
        assertThat(metadata).doesNotContainKeys("identity_adapter", "principal_type");
    }
}
