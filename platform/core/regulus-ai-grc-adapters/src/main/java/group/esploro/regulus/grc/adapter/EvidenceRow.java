package group.esploro.regulus.grc.adapter;

import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Builds the vendor row for one {@link GrcEvidenceEnvelope} using the tenant's
 * {@code fieldMappings} (envelope field name → vendor column name).
 *
 * <p>An envelope field that is absent (for example {@code auditEventLink}) or a mapping for a
 * field that does not exist is simply left out of the row, so the JSON never carries a null
 * member and never a column named {@code null}.
 */
final class EvidenceRow {

    private EvidenceRow() {
    }

    static Map<String, Object> of(GrcEvidenceEnvelope envelope, Map<String, String> fieldMappings) {
        Map<String, Object> values = valuesOf(envelope);
        Map<String, Object> row = new HashMap<>();
        fieldMappings.forEach((field, column) ->
                Optional.ofNullable(values.get(field)).ifPresent(value -> row.put(column, value)));
        return row;
    }

    private static Map<String, Object> valuesOf(GrcEvidenceEnvelope envelope) {
        Map<String, Object> values = new HashMap<>();
        values.put("eventId", envelope.eventId());
        values.put("occurredAt", envelope.occurredAt().toString());
        values.put("controlFrameworkId", envelope.controlFrameworkId());
        values.put("controlId", envelope.controlId());
        values.put("kind", envelope.kind().name());
        values.put("actor", envelope.actor());
        values.put("result", envelope.result());
        Optional.ofNullable(envelope.complianceProfileId())
                .ifPresent(profile -> values.put("complianceProfileId", profile));
        Optional.ofNullable(envelope.regulationClause())
                .ifPresent(clause -> values.put("regulationClause", clause));
        Optional.ofNullable(envelope.auditEventLink()).map(URI::toString)
                .ifPresent(link -> values.put("auditEventLink", link));
        return values;
    }
}
