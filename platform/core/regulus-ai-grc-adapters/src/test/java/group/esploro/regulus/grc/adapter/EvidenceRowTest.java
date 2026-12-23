package group.esploro.regulus.grc.adapter;

import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceRowTest {

    private static GrcEvidenceEnvelope envelope(String complianceProfileId, String regulationClause) {
        return new GrcEvidenceEnvelope(
                "01J6X4ABCDEFG", Instant.parse("2026-05-14T11:23:09.123Z"),
                "iso-42001", "A.7.3", complianceProfileId, regulationClause,
                EvidenceKind.CONTROL_TEST, "user:1", "pass",
                Map.of("mechanism", "pii-redaction"),
                URI.create("regulus-audit://01J6X4ABCDEFG"));
    }

    @Test
    void mapsComplianceProfileIdAndRegulationClause() {
        Map<String, Object> row = EvidenceRow.of(
                envelope("uk-gdpr", "Art. 25"),
                Map.of("complianceProfileId", "u_profile", "regulationClause", "u_regulation"));

        assertThat(row).containsEntry("u_profile", "uk-gdpr")
                .containsEntry("u_regulation", "Art. 25");
    }

    @Test
    void omitsNullComplianceProfileIdAndRegulationClause() {
        Map<String, Object> row = EvidenceRow.of(
                envelope(null, null),
                Map.of("complianceProfileId", "u_profile", "regulationClause", "u_regulation"));

        assertThat(row).isEmpty();
    }

    @Test
    void ignoresMappingsForUnknownFields() {
        Map<String, Object> row = EvidenceRow.of(
                envelope("uk-gdpr", "Art. 25"),
                Map.of("nope", "u_unknown", "eventId", "u_external_id"));

        assertThat(row).containsExactly(Map.entry("u_external_id", "01J6X4ABCDEFG"));
    }
}
