package group.esploro.regulus.observability.audit.integrity;

import group.esploro.regulus.observability.audit.AuditEvent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads sealed audit chains from the {@code audit_events} table that
 * {@code DatabaseAuditSink} writes, in the same {@link SealedAuditEvent} shape
 * as the JSONL file, so the same verifier applies to both.
 *
 * <p>Rows written without integrity enabled have no chain columns and belong to
 * no chain; they are ignored.
 */
public final class JdbcAuditChainReader {

    private static final String LIST_CHAINS_SQL =
            "SELECT DISTINCT chain_id FROM audit_events WHERE chain_id IS NOT NULL ORDER BY chain_id";

    private static final String READ_CHAIN_SQL =
            "SELECT event_json, chain_id, chain_index, prev_hash, event_hash, signature, key_id "
                    + "FROM audit_events WHERE chain_id = ? ORDER BY chain_index";

    private JdbcAuditChainReader() {
    }

    /** Chain ids present in {@code audit_events}, in alphabetical order. */
    public static List<String> listChains(Connection connection) throws SQLException {
        List<String> chains = new ArrayList<>();
        try (PreparedStatement stmt = connection.prepareStatement(LIST_CHAINS_SQL);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                chains.add(rs.getString(1));
            }
        }
        return chains;
    }

    /** Sealed events of one chain in {@code chain_index} order. */
    public static List<SealedAuditEvent> readChain(Connection connection, String chainId) throws SQLException {
        List<SealedAuditEvent> events = new ArrayList<>();
        try (PreparedStatement stmt = connection.prepareStatement(READ_CHAIN_SQL)) {
            stmt.setString(1, chainId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    AuditEvent event = CanonicalAuditJson.read(rs.getString("event_json"), AuditEvent.class);
                    String keyId = rs.getString("key_id");
                    events.add(new SealedAuditEvent(
                            event,
                            rs.getString("chain_id"),
                            rs.getLong("chain_index"),
                            rs.getString("prev_hash"),
                            rs.getString("event_hash"),
                            Optional.ofNullable(rs.getString("signature")),
                            keyId == null ? "" : keyId));
                }
            }
        }
        return events;
    }
}
