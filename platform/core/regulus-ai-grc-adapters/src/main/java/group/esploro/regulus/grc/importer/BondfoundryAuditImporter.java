package group.esploro.regulus.grc.importer;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import group.esploro.regulus.grc.EvidenceKind;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Imports bondfoundry's {@code audit_events} export (a JSON array of rows) into
 * {@link GrcEvidenceEnvelope} records tagged with FINOS AIGF control ids.
 *
 * <p>Before mapping anything, the importer re-checks bondfoundry's per-tenant hash chain:
 * {@code row_hash = sha256(prev_hash + "|" + canonical_json(row))}, starting from 64 zeros for
 * each tenant, where {@code canonical_json} matches bondfoundry's {@code audit/chain.py}
 * ({@code json.dumps(..., sort_keys=True, separators=(",", ":"))} over {@link #CANONICAL_KEYS},
 * plus {@code policy_sha256} when present). If any row does not verify, the whole file is
 * refused, naming the line and row, so a broken chain is never imported as partial evidence.
 * No bondfoundry classes or packages are required.
 *
 * <p>Each tenant's rows are verified in ascending {@code id} order, whatever order they appear
 * in the file; envelopes are returned in file order. Rows without {@code prev_hash} or
 * {@code row_hash} (written before bondfoundry hash-chained its audit log) are refused.
 *
 * <p><strong>What {@code chain_verified=true} proves:</strong> the rows in the file are internally
 * consistent, i.e. none was edited or removed from the start or middle of a tenant's chain. It
 * cannot show that rows were not removed from the <em>end</em>, because what remains is still a
 * valid chain. To detect that, compare each tenant's final {@code row_hash} and row count, which
 * {@link #verifyChain(Path)} returns and {@link #read(Path)} logs at INFO, with bondfoundry's
 * current chain head.
 */
public final class BondfoundryAuditImporter implements EvidenceImporter {

    static final String ZERO_HASH = "0".repeat(64);

    /** The row fields bondfoundry hashes, in its {@code _CANONICAL_KEYS} order (output is sorted anyway). */
    static final List<String> CANONICAL_KEYS = List.of(
            "id", "ts", "tenant_id", "actor_id", "actor_kind", "portfolio_id", "tool", "tier",
            "event_type", "notional_usd", "request_payload", "result", "rule_text", "rule_source",
            "rationale", "correlation_id", "approval_id", "framework_ref");

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    private static final Logger log = LoggerFactory.getLogger(BondfoundryAuditImporter.class);

    /**
     * Python's {@code sort_keys} order: by Unicode code point. {@link String#compareTo} compares
     * UTF-16 units instead, which puts characters outside the BMP (such as emoji) before
     * {@code U+E000..U+FFFF} and would make valid rows fail verification.
     */
    static final Comparator<String> CODE_POINT_ORDER = (a, b) -> {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    };

    /** The end of one tenant's verified chain: compare with bondfoundry's head to detect a truncated export. */
    public record TenantChainHead(String tenantId, int rowCount, String finalRowHash) {
    }

    @Override
    public String format() {
        return "bondfoundry-audit-json";
    }

    @Override
    public List<GrcEvidenceEnvelope> read(Path file) throws IOException {
        List<Row> rows = readRows(file);
        for (TenantChainHead head : verifyChain(rows)) {
            log.info("bondfoundry chain verified: tenant={} rows={} finalRowHash={}",
                    head.tenantId(), head.rowCount(), head.finalRowHash());
        }
        List<GrcEvidenceEnvelope> envelopes = new ArrayList<>();
        for (Row row : rows) {
            try {
                envelopes.addAll(toEnvelopes(row.json()));
            } catch (IOException | RuntimeException e) {
                throw new IOException("line " + row.line() + ": " + e.getMessage(), e);
            }
        }
        return envelopes;
    }

    /**
     * Verifies {@code file}'s hash chain without mapping it, returning each tenant's row count and
     * final {@code row_hash} in order of first appearance.
     *
     * @throws IOException if the file is malformed or any row does not verify
     */
    public List<TenantChainHead> verifyChain(Path file) throws IOException {
        return verifyChain(readRows(file));
    }

    private record Row(int line, JsonNode json) {
    }

    private static List<Row> readRows(Path file) throws IOException {
        List<Row> rows = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file);
             JsonParser parser = MAPPER.getFactory().createParser(in)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new IOException("line " + parser.currentTokenLocation().getLineNr()
                        + ": expected a JSON array of audit rows");
            }
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                int line = parser.currentTokenLocation().getLineNr();
                if (token != JsonToken.START_OBJECT) {
                    throw new IOException("line " + line + ": expected a JSON object");
                }
                rows.add(new Row(line, MAPPER.readTree(parser)));
            }
            if (parser.nextToken() != null) {
                throw new IOException("line " + parser.currentTokenLocation().getLineNr()
                        + ": unexpected content after the array");
            }
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("line ")) {
                throw e;
            }
            throw new IOException(file.getFileName() + ": " + e.getMessage(), e);
        }
        return rows;
    }

    private static List<TenantChainHead> verifyChain(List<Row> rows) throws IOException {
        Map<String, List<Row>> byTenant = new LinkedHashMap<>();
        for (Row row : rows) {
            String tenant = required(row.json(), "tenant_id", row.line());
            byTenant.computeIfAbsent(tenant, t -> new ArrayList<>()).add(row);
        }
        List<TenantChainHead> heads = new ArrayList<>();
        for (Map.Entry<String, List<Row>> tenant : byTenant.entrySet()) {
            List<NumberedRow> chain = new ArrayList<>();
            for (Row row : tenant.getValue()) {
                chain.add(new NumberedRow(numericId(row), row));
            }
            chain.sort(Comparator.comparing(NumberedRow::id));
            String expectedPrevious = ZERO_HASH;
            BigInteger previousId = null;
            for (NumberedRow numbered : chain) {
                Row row = numbered.row();
                JsonNode json = row.json();
                String id = numbered.id().toString();
                if (numbered.id().equals(previousId)) {
                    throw broken(row, tenant.getKey(), id, "duplicate id");
                }
                String previous = text(json, "prev_hash");
                String rowHash = text(json, "row_hash");
                if (previous == null || rowHash == null) {
                    throw broken(row, tenant.getKey(), id,
                            "missing prev_hash or row_hash; rows written before hash chaining are not supported");
                }
                if (!expectedPrevious.equals(previous)) {
                    throw broken(row, tenant.getKey(), id, "prev_hash does not match the previous row of this tenant");
                }
                if (!rowHash.equals(rowHash(previous, json))) {
                    throw broken(row, tenant.getKey(), id, "row_hash does not match the row's contents");
                }
                expectedPrevious = rowHash;
                previousId = numbered.id();
            }
            heads.add(new TenantChainHead(tenant.getKey(), chain.size(), expectedPrevious));
        }
        return heads;
    }

    private record NumberedRow(BigInteger id, Row row) {
    }

    private static BigInteger numericId(Row row) throws IOException {
        JsonNode id = row.json().get("id");
        if (id == null || id.isNull()) {
            throw new IOException("line " + row.line() + ": missing id");
        }
        try {
            return new BigInteger(id.asText());
        } catch (NumberFormatException e) {
            throw new IOException("line " + row.line() + ": id is not an integer: " + id.asText(), e);
        }
    }

    private static IOException broken(Row row, String tenant, String id, String reason) {
        return new IOException("line " + row.line() + ": bondfoundry hash chain broken for tenant "
                + tenant + " at row " + id + " (" + reason + "); refusing to import");
    }

    /** {@code sha256(prev_hash + "|" + canonical_json(row))} as lower-case hex, as in bondfoundry. */
    static String rowHash(String previousHash, JsonNode row) {
        String canonical = canonicalJson(row);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((previousHash + "|" + canonical).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** bondfoundry's {@code canonical_row_json}: the canonical keys (missing as null) plus non-null policy_sha256. */
    static String canonicalJson(JsonNode row) {
        Map<String, JsonNode> data = new TreeMap<>(CODE_POINT_ORDER);
        for (String key : CANONICAL_KEYS) {
            data.put(key, row.path(key).isMissingNode() ? null : row.get(key));
        }
        JsonNode policyDigest = row.get("policy_sha256");
        if (policyDigest != null && !policyDigest.isNull()) {
            data.put("policy_sha256", policyDigest);
        }
        StringBuilder out = new StringBuilder();
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, JsonNode> entry : data.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            writeString(out, entry.getKey());
            out.append(':');
            writeValue(out, entry.getValue());
        }
        return out.append('}').toString();
    }

    /** Writes {@code node} the way Python's {@code json.dumps(sort_keys=True, separators=(",", ":"))} does. */
    private static void writeValue(StringBuilder out, JsonNode node) {
        if (node == null || node.isNull()) {
            out.append("null");
        } else if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>(CODE_POINT_ORDER);
            node.fields().forEachRemaining(field -> sorted.put(field.getKey(), field.getValue()));
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonNode> entry : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(out, entry.getKey());
                out.append(':');
                writeValue(out, entry.getValue());
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                writeValue(out, node.get(i));
            }
            out.append(']');
        } else if (node.isTextual()) {
            writeString(out, node.textValue());
        } else if (node.isBoolean()) {
            out.append(node.booleanValue() ? "true" : "false");
        } else if (node.isIntegralNumber()) {
            out.append(node.bigIntegerValue());
        } else if (node.isNumber()) {
            out.append(pythonFloat(node.doubleValue()));
        } else {
            writeString(out, node.asText());
        }
    }

    /** Python's {@code ensure_ascii=True} string encoding: everything outside printable ASCII is escaped. */
    private static void writeString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /** Python's {@code repr(float)}: shortest digits, fixed notation for exponents -4..15, else {@code 1e+16} style. */
    static String pythonFloat(double value) {
        if (Double.isNaN(value)) {
            return "NaN";
        }
        if (Double.isInfinite(value)) {
            return value > 0 ? "Infinity" : "-Infinity";
        }
        if (value == 0) {
            return (1 / value < 0) ? "-0.0" : "0.0";
        }
        BigDecimal decimal = new BigDecimal(Double.toString(value)).stripTrailingZeros();
        String digits = decimal.unscaledValue().abs().toString();
        int exponent = digits.length() - 1 - decimal.scale();
        String sign = value < 0 ? "-" : "";
        if (exponent >= -4 && exponent < 16) {
            String plain = decimal.abs().toPlainString();
            return sign + (plain.contains(".") ? plain : plain + ".0");
        }
        String mantissa = digits.length() == 1 ? digits : digits.charAt(0) + "." + digits.substring(1);
        return sign + mantissa + "e" + (exponent < 0 ? "-" : "+") + String.format(Locale.ROOT, "%02d", Math.abs(exponent));
    }

    private static List<GrcEvidenceEnvelope> toEnvelopes(JsonNode row) throws IOException {
        String tenant = text(row, "tenant_id");
        String id = text(row, "id");
        String eventType = text(row, "event_type");
        if (eventType == null) {
            throw new IOException("missing event_type");
        }
        String ts = text(row, "ts");
        if (ts == null) {
            throw new IOException("missing ts");
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(ts);
        } catch (RuntimeException e) {
            throw new IOException("invalid ts: " + ts, e);
        }

        JsonNode frameworkRef = row.path("framework_ref");
        // Duplicate, null and blank control ids are skipped so each control yields one envelope.
        Set<String> controls = new LinkedHashSet<>();
        Iterator<JsonNode> listed = frameworkRef.path("controls").elements();
        while (listed.hasNext()) {
            JsonNode control = listed.next();
            if (control != null && !control.isNull() && !control.asText().isBlank()) {
                controls.add(control.asText());
            }
        }
        if (controls.isEmpty()) {
            controls.add(eventType);
        }

        EvidenceKind kind = switch (eventType) {
            case "POLICY_VIOLATION", "APPROVAL_REQUESTED" -> EvidenceKind.POLICY_ENFORCEMENT;
            case "APPROVAL_RESOLVED", "T3_SECOND_APPROVAL" -> EvidenceKind.EXCEPTION;
            default -> EvidenceKind.CONTROL_TEST;
        };
        String result = "TOOL_FAIL".equals(eventType) ? "fail" : "pass";
        String baseId = "bondfoundry-" + tenant + "-" + id;

        List<GrcEvidenceEnvelope> envelopes = new ArrayList<>();
        for (String control : controls) {
            Map<String, Object> attributes = new LinkedHashMap<>();
            attributes.put("source", "bondfoundry");
            putIfPresent(attributes, "tool", text(row, "tool"));
            putIfPresent(attributes, "tier", text(row, "tier"));
            putIfPresent(attributes, "rule_text", text(row, "rule_text"));
            putIfPresent(attributes, "rule_source", text(row, "rule_source"));
            putIfPresent(attributes, "risks_addressed", plain(frameworkRef.get("risks_addressed")));
            putIfPresent(attributes, "cross_refs", plain(frameworkRef.get("cross_refs")));
            attributes.put("row_hash", text(row, "row_hash"));
            attributes.put("chain_verified", true);
            envelopes.add(new GrcEvidenceEnvelope(
                    controls.size() > 1 ? baseId + "-" + control : baseId,
                    occurredAt,
                    "finos-aigf",
                    control,
                    null,
                    null,
                    kind,
                    text(row, "actor_id"),
                    result,
                    attributes,
                    null));
        }
        return envelopes;
    }

    private static Object plain(JsonNode node) {
        return node == null || node.isNull() ? null : MAPPER.convertValue(node, Object.class);
    }

    private static String required(JsonNode row, String field, int line) throws IOException {
        String value = text(row, field);
        if (value == null) {
            throw new IOException("line " + line + ": missing " + field);
        }
        return value;
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = parent.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static void putIfPresent(Map<String, Object> attributes, String key, Object value) {
        if (value != null) {
            attributes.put(key, value);
        }
    }
}
