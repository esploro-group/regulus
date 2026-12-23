package group.esploro.regulus.grc.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Fixtures:
 * <ul>
 *   <li>{@code bondfoundry-audit-chain.json}: copied unchanged from bondfoundry's
 *       {@code scripts/fixtures/audit_chain.json} at commit
 *       {@code 41ddb5b81758c96bc678e0878be964d26b6c3244} (four rows, two tenants).</li>
 *   <li>{@code bondfoundry-two-controls.json}: three synthetic rows hashed with bondfoundry's
 *       {@code canonical_row_json} / {@code compute_row_hash} rules, because none of the exported rows has
 *       AIGF controls. They cover two controls on one row, non-ASCII text, floats in every
 *       {@code repr} form and {@code policy_sha256}.</li>
 * </ul>
 */
class BondfoundryAuditImporterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BondfoundryAuditImporter importer = new BondfoundryAuditImporter();

    @TempDir
    Path dir;

    @Test
    void formatIsStable() {
        assertThat(importer.format()).isEqualTo("bondfoundry-audit-json");
    }

    @Test
    void theExportedFixtureVerifiesAndMapsOneEnvelopePerRow() throws Exception {
        List<GrcEvidenceEnvelope> envelopes = importer.read(fixture("bondfoundry-audit-chain.json"));

        assertThat(envelopes).extracting(GrcEvidenceEnvelope::eventId).containsExactly(
                "bondfoundry-demo-1", "bondfoundry-demo-2", "bondfoundry-demo-3", "bondfoundry-holdco-4");
        GrcEvidenceEnvelope first = envelopes.get(0);
        assertThat(first.occurredAt()).isEqualTo(Instant.parse("2026-05-01T00:00:00Z"));
        assertThat(first.controlFrameworkId()).isEqualTo("finos-aigf");
        // No AIGF controls on the row, so the event type stands in for the control id.
        assertThat(first.controlId()).isEqualTo("TOOL_INVOKE");
        assertThat(first.kind()).isEqualTo(EvidenceKind.CONTROL_TEST);
        assertThat(first.result()).isEqualTo("pass");
        assertThat(first.complianceProfileId()).isNull();
        assertThat(first.auditEventLink()).isNull();
        assertThat(first.attributes())
                .containsEntry("source", "bondfoundry")
                .containsEntry("chain_verified", true)
                .containsKey("row_hash");
        assertThat(envelopes).allSatisfy(e -> assertThat(e.attributes()).containsEntry("chain_verified", true));
    }

    @Test
    void aRowWithTwoAigfControlsYieldsTwoEnvelopes() throws Exception {
        List<GrcEvidenceEnvelope> envelopes = importer.read(fixture("bondfoundry-two-controls.json"));

        List<GrcEvidenceEnvelope> violation = envelopes.stream()
                .filter(e -> e.eventId().startsWith("bondfoundry-desk-a-11-"))
                .toList();
        assertThat(violation).extracting(GrcEvidenceEnvelope::eventId)
                .containsExactly("bondfoundry-desk-a-11-AIR-PREV-18", "bondfoundry-desk-a-11-AIR-PREV-9");
        assertThat(violation).extracting(GrcEvidenceEnvelope::controlId)
                .containsExactly("AIR-PREV-18", "AIR-PREV-9");
        assertThat(violation).allSatisfy(e -> {
            assertThat(e.kind()).isEqualTo(EvidenceKind.POLICY_ENFORCEMENT);
            assertThat(e.actor()).isEqualTo("trader:priya");
            assertThat(e.attributes())
                    .containsEntry("rule_text", "Single-name limit exceeded")
                    .containsEntry("rule_source", "policy.yaml:limits.single_name")
                    .containsEntry("risks_addressed", List.of("AIR-OP-4"))
                    .containsEntry("cross_refs", Map.of("eu_ai_act", List.of("Art. 14")));
        });
    }

    @Test
    void eventTypesMapToKindAndResult() throws Exception {
        List<GrcEvidenceEnvelope> envelopes = importer.read(fixture("bondfoundry-two-controls.json"));

        GrcEvidenceEnvelope approval = envelope(envelopes, "bondfoundry-desk-a-12");
        assertThat(approval.kind()).isEqualTo(EvidenceKind.EXCEPTION);
        assertThat(approval.controlId()).isEqualTo("AIR-PREV-18");
        assertThat(approval.result()).isEqualTo("pass");

        GrcEvidenceEnvelope failure = envelope(envelopes, "bondfoundry-desk-a-13");
        assertThat(failure.kind()).isEqualTo(EvidenceKind.CONTROL_TEST);
        assertThat(failure.controlId()).isEqualTo("TOOL_FAIL");
        assertThat(failure.result()).isEqualTo("fail");
    }

    @Test
    void changingOneCharacterOfARequestPayloadRefusesTheImport() throws Exception {
        ArrayNode rows = (ArrayNode) MAPPER.readTree(fixture("bondfoundry-audit-chain.json").toFile());
        ((ObjectNode) rows.get(1).get("request_payload")).put("quantity", "1001");
        Path edited = dir.resolve("edited.json");
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(edited.toFile(), rows);

        assertThatThrownBy(() -> importer.read(edited))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("tenant demo at row 2")
                .hasMessageContaining("row_hash does not match")
                .hasMessageContaining("refusing to import")
                .hasMessageStartingWith("line ");
    }

    @Test
    void aRemovedRowBreaksTheLinkAndRefusesTheImport() throws Exception {
        ArrayNode rows = (ArrayNode) MAPPER.readTree(fixture("bondfoundry-audit-chain.json").toFile());
        rows.remove(1);
        Path edited = dir.resolve("removed.json");
        MAPPER.writeValue(edited.toFile(), rows);

        assertThatThrownBy(() -> importer.read(edited))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("tenant demo at row 3")
                .hasMessageContaining("prev_hash does not match");
    }

    @Test
    void malformedInputNamesTheLine() throws Exception {
        Path notAnArray = Files.writeString(dir.resolve("object.json"), "{\"id\": 1}\n");
        Path notAnObject = Files.writeString(dir.resolve("number.json"), "[\n  {\"id\": 1},\n  42\n]\n");

        assertThatThrownBy(() -> importer.read(notAnArray))
                .isInstanceOf(IOException.class)
                .hasMessage("line 1: expected a JSON array of audit rows");
        assertThatThrownBy(() -> importer.read(notAnObject))
                .isInstanceOf(IOException.class)
                .hasMessage("line 3: expected a JSON object");
    }

    @ParameterizedTest
    @CsvSource({
            "99.875, 99.875",
            "0.0425, 0.0425",
            "1.5e-05, 1.5e-05",
            "0.0001, 0.0001",
            "12345678.9, 12345678.9",
            "1e16, 1e+16",
            "1234567890123456.0, 1234567890123456.0",
            "-0.5, -0.5",
            "5.0, 5.0"
    })
    void floatsAreWrittenLikePythonRepr(double value, String expected) {
        assertThat(BondfoundryAuditImporter.pythonFloat(value)).isEqualTo(expected);
    }

    private Path fixture(String name) throws URISyntaxException {
        return Path.of(getClass().getResource("/group/esploro/regulus/grc/importer/" + name).toURI());
    }

    private static GrcEvidenceEnvelope envelope(List<GrcEvidenceEnvelope> envelopes, String eventId) {
        return envelopes.stream().filter(e -> e.eventId().equals(eventId)).findFirst().orElseThrow();
    }
}
