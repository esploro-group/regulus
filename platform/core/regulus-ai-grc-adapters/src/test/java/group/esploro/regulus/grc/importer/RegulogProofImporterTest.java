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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegulogProofImporterTest {

    /**
     * Fixtures follow the proof record shape produced by
     * regulog_core.provenance.make_proof_record at esploro-group/regulog@d0e0804.
     */
    private final RegulogProofImporter importer = new RegulogProofImporter();

    @Test
    void formatIsStable() {
        assertThat(importer.format()).isEqualTo("regulog-proof-dir");
    }

    @Test
    void mapsEachProofAndRulePackToItsEnvelope() throws IOException, URISyntaxException {
        Path fixtureDir = Path.of(getClass().getResource(
                "/group/esploro/regulus/grc/importer/regulog-proofs").toURI());

        List<GrcEvidenceEnvelope> envelopes = importer.read(fixtureDir);

        assertThat(envelopes).hasSize(3);

        GrcEvidenceEnvelope released = envelopes.get(0);
        assertThat(released.eventId()).isEqualTo("REGULOG-20261220-100000-released01");
        assertThat(released.occurredAt()).isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(released.controlFrameworkId()).isEqualTo("regulog-rule-pack");
        assertThat(released.controlId()).isEqualTo("carveout:uk_fca");
        assertThat(released.complianceProfileId()).isNull();
        assertThat(released.regulationClause()).isNull();
        assertThat(released.kind()).isEqualTo(EvidenceKind.CONTROL_TEST);
        assertThat(released.actor()).isEqualTo("human:alice");
        assertThat(released.result()).isEqualTo("pass");
        assertThat(released.auditEventLink()).isNull();
        assertThat(released.attributes()).containsEntry("source", "regulog")
                .containsEntry("verdict", "released")
                .containsEntry("regulog_version", "0.3.0")
                .containsEntry("decision_id", "decision-released-001")
                .containsEntry("rule_pack_digest", "a".repeat(64))
                .doesNotContainKey("verdict_raw");

        GrcEvidenceEnvelope blockedUk = envelopes.get(1);
        assertThat(blockedUk.eventId()).isEqualTo("REGULOG-20261220-100100-blocked01");
        assertThat(blockedUk.controlId()).isEqualTo("carveout:uk_fca");
        assertThat(blockedUk.regulationClause()).isEqualTo("FCA-COP-12.2");
        assertThat(blockedUk.kind()).isEqualTo(EvidenceKind.POLICY_ENFORCEMENT);
        assertThat(blockedUk.actor()).isEqualTo("regulog");
        assertThat(blockedUk.result()).isEqualTo("pass");
        assertThat(blockedUk.attributes()).containsEntry("verdict", "blocked")
                .containsEntry("rule_pack_digest", "b" + "1".repeat(63))
                .containsEntry("verdict_raw", Map.of("future_field", "kept in verdict_raw"));

        GrcEvidenceEnvelope blockedEu = envelopes.get(2);
        assertThat(blockedEu.controlId()).isEqualTo("eu_ai_act");
        assertThat(blockedEu.kind()).isEqualTo(EvidenceKind.POLICY_ENFORCEMENT);
        assertThat(blockedEu.attributes()).containsEntry("rule_pack_digest", "c" + "2".repeat(63));
    }

    @Test
    void failsWithFileNameWhenVerdictIsMissing(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("missing-verdict.json");
        Files.writeString(file, "{\"proof_id\":\"P1\",\"evaluated_at\":\"2026-12-20T10:00:00Z\"}",
                StandardCharsets.UTF_8);

        assertThatThrownBy(() -> importer.read(tempDir))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing-verdict.json")
                .hasMessageContaining("missing verdict");
    }
}
