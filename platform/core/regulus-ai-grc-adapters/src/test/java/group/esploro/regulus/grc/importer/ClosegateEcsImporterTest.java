package group.esploro.regulus.grc.importer;

import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClosegateEcsImporterTest {

    private final ClosegateEcsImporter importer = new ClosegateEcsImporter();

    @Test
    void formatIsStable() {
        assertThat(importer.format()).isEqualTo("closegate-ecs-jsonl");
    }

    @Test
    void mapsEachFixtureLineToItsEnvelope() throws IOException, URISyntaxException {
        Path fixture = Path.of(getClass().getResource(
                "/group/esploro/regulus/grc/importer/closegate-audit.jsonl").toURI());

        List<GrcEvidenceEnvelope> envelopes = importer.read(fixture);

        assertThat(envelopes).hasSize(4);

        GrcEvidenceEnvelope violation = envelopes.get(0);
        assertThat(violation.eventId()).isEqualTo("closegate-audit-101");
        assertThat(violation.occurredAt()).isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(violation.controlFrameworkId()).isEqualTo("closegate-policy");
        assertThat(violation.controlId()).isEqualTo("SOD_SAME_ACTOR");
        assertThat(violation.complianceProfileId()).isNull();
        assertThat(violation.regulationClause()).isNull();
        assertThat(violation.kind()).isEqualTo(EvidenceKind.POLICY_ENFORCEMENT);
        assertThat(violation.actor()).isEqualTo("human:alice");
        assertThat(violation.result()).isEqualTo("pass");
        assertThat(violation.auditEventLink()).isNull();
        assertThat(violation.attributes()).containsEntry("source", "closegate")
                .containsEntry("sequence", "1")
                .containsEntry("event_action", "POLICY_VIOLATION")
                .containsEntry("rule_text", "Same actor cannot submit and approve")
                .containsEntry("rule_source", "policy.yaml:rules.sod");

        GrcEvidenceEnvelope approval = envelopes.get(1);
        assertThat(approval.eventId()).isEqualTo("closegate-audit-102");
        assertThat(approval.controlId()).isEqualTo("FOUR_EYES");
        assertThat(approval.kind()).isEqualTo(EvidenceKind.POLICY_ENFORCEMENT);
        assertThat(approval.result()).isEqualTo("pass");
        assertThat(approval.attributes()).doesNotContainKey("rule_source");

        GrcEvidenceEnvelope match = envelopes.get(2);
        assertThat(match.eventId()).isEqualTo("closegate-audit-103");
        assertThat(match.controlId()).isEqualTo("MATCH_CONFIRMED");
        assertThat(match.kind()).isEqualTo(EvidenceKind.CONTROL_TEST);
        assertThat(match.result()).isEqualTo("pass");
        assertThat(match.actor()).isEqualTo("engine:blotter");
        assertThat(match.attributes()).doesNotContainKeys("rule_text", "rule_source");

        GrcEvidenceEnvelope deadLetter = envelopes.get(3);
        assertThat(deadLetter.eventId()).isEqualTo("closegate-audit-104");
        assertThat(deadLetter.controlId()).isEqualTo("OUTBOX_DEAD_LETTER");
        assertThat(deadLetter.kind()).isEqualTo(EvidenceKind.INCIDENT);
        assertThat(deadLetter.result()).isEqualTo("fail");
    }

    @Test
    void reportsLineNumberOnMalformedLine(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("broken.jsonl");
        Files.writeString(file,
                "{\"@timestamp\":\"2026-12-20T10:00:00Z\",\"event\":{\"id\":\"closegate-audit-1\",\"action\":\"MATCH_CONFIRMED\"}}\n"
                + "{not json}\n",
                StandardCharsets.UTF_8);

        assertThatThrownBy(() -> importer.read(file))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("line 2");
    }
}
