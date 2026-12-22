package group.esploro.regulus.observability.audit.sink;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLogger.RejectionHandler;
import group.esploro.regulus.observability.audit.integrity.CanonicalAuditJson;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Persists audit events rejected before sealing into {@code audit_dead_letters}.
 * Stores only identifiers, the failed check and a SHA-256 hash of the canonical
 * event JSON; the event contents themselves are never written.
 */
public class DatabaseRejectionHandler implements RejectionHandler {

    private static final Logger log = LoggerFactory.getLogger(DatabaseRejectionHandler.class);

    public static final String DEFAULT_TENANT_ID = "default";
    public static final String ERROR_CLASS = "validation";

    private static final int MAX_ID_LENGTH = 256;
    private static final int MAX_MESSAGE_LENGTH = 500;

    private static final String INSERT_SQL = """
        INSERT INTO audit_dead_letters (
            event_id, event_type, correlation_id, tenant_id, occurred_at,
            error_class, error_message, event_hash
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private final DataSource dataSource;
    private final String tenantId;
    private final Counter deadLettered;

    public DatabaseRejectionHandler(DataSource dataSource, String tenantId) {
        this(dataSource, tenantId, null);
    }

    public DatabaseRejectionHandler(DataSource dataSource, String tenantId, MeterRegistry meterRegistry) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.tenantId = tenantId == null || tenantId.isBlank() ? DEFAULT_TENANT_ID : tenantId;
        this.deadLettered = meterRegistry == null ? null : Counter.builder("regulus.audit.dead_lettered")
            .description("Audit events written to the dead-letter table")
            .register(meterRegistry);
    }

    @Override
    public void onRejected(AuditEvent event, String reason) {
        if (event == null) {
            return;
        }
        String eventId = truncate(event.eventId(), MAX_ID_LENGTH);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(INSERT_SQL)) {
            int i = 1;
            stmt.setString(i++, eventId);
            stmt.setString(i++, event.type() == null ? null : event.type().name());
            stmt.setString(i++, truncate(event.correlationId(), MAX_ID_LENGTH));
            stmt.setString(i++, tenantId);
            if (event.timestamp() == null) {
                stmt.setNull(i++, Types.TIMESTAMP_WITH_TIMEZONE);
            } else {
                stmt.setTimestamp(i++, Timestamp.from(event.timestamp()));
            }
            stmt.setString(i++, ERROR_CLASS);
            stmt.setString(i++, truncate(reason, MAX_MESSAGE_LENGTH));
            stmt.setString(i++, sha256Hex(event));
            stmt.executeUpdate();
            log.warn("Dead-lettered audit event {}: {}", eventId, reason);
            if (deadLettered != null) {
                deadLettered.increment();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(
                "Failed to store rejected audit event " + eventId, e);
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.codePointCount(0, value.length()) <= maxLength) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxLength));
    }

    private static String sha256Hex(AuditEvent event) {
        try {
            byte[] canonical = CanonicalAuditJson.string(event).getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
