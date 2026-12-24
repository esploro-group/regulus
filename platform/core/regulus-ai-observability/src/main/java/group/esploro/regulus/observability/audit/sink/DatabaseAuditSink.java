package group.esploro.regulus.observability.audit.sink;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLogger.AuditSink;
import group.esploro.regulus.observability.audit.integrity.CanonicalAuditJson;
import group.esploro.regulus.observability.audit.integrity.ChainHead;
import group.esploro.regulus.observability.audit.integrity.ChainHeadStore;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Database audit sink for persistent audit storage.
 * Supports batching for performance optimization.
 *
 * <p>When the logger seals events ({@link #writeSealed(SealedAuditEvent)}),
 * the row keeps the chain identity and artefacts: {@code chain_id},
 * {@code chain_index}, {@code prev_hash}, {@code event_hash}, the signature
 * columns and the canonical event JSON that was hashed. The sink also answers
 * {@link ChainHeadStore#findHead(String)} from the stored rows, so a restarted
 * writer resumes its chain from the last committed event.
 */
public class DatabaseAuditSink implements AuditSink, ChainHeadStore, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DatabaseAuditSink.class);

    /** Tenant id stored on rows written through the constructor without a tenant. */
    public static final String DEFAULT_TENANT_ID = "default";

    private static final String INSERT_SQL = """
        INSERT INTO audit_events (
            id, correlation_id, event_type, timestamp, user_id, agent_id,
            model_id, tool_name, input_summary, output_summary, outcome,
            duration_ms, token_count, estimated_cost, policy_decision,
            policy_violations, lei, purpose_code, consent_granted,
            kill_switch_active, metadata_json, source_ip, user_agent, created_at,
            tenant_id, jurisdiction, chain_id, chain_index, prev_hash, event_hash,
            signature, key_id, event_json
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP,
                  ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private static final String CHAIN_HEAD_SQL = """
        SELECT chain_index, event_hash
        FROM audit_events
        WHERE chain_id = ?
        ORDER BY chain_index DESC
        LIMIT 1
        """;

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final int batchSize;
    private final long flushIntervalMs;
    private final String tenantId;
    private final String jurisdiction;

    private final BlockingQueue<QueuedEvent> eventQueue;
    private final ScheduledExecutorService scheduler;
    private final AtomicLong writtenCount = new AtomicLong(0);
    private final AtomicLong failedCount = new AtomicLong(0);

    public DatabaseAuditSink(DataSource dataSource, int batchSize, long flushIntervalMs) {
        this(dataSource, batchSize, flushIntervalMs, DEFAULT_TENANT_ID, null);
    }

    public DatabaseAuditSink(DataSource dataSource, int batchSize, long flushIntervalMs,
                             String tenantId, String jurisdiction) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.batchSize = batchSize;
        this.flushIntervalMs = flushIntervalMs;
        this.tenantId = tenantId == null || tenantId.isBlank() ? DEFAULT_TENANT_ID : tenantId;
        this.jurisdiction = jurisdiction == null || jurisdiction.isBlank() ? null : jurisdiction;

        this.objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        this.eventQueue = new LinkedBlockingQueue<>(10000);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "audit-db-flusher");
            t.setDaemon(true);
            return t;
        });

        // Schedule periodic flush
        scheduler.scheduleAtFixedRate(this::flushBatch, flushIntervalMs, flushIntervalMs, TimeUnit.MILLISECONDS);

        log.info("Database audit sink initialized: batchSize={}, flushInterval={}ms, tenant={}",
            batchSize, flushIntervalMs, this.tenantId);
    }

    @Override
    public void write(AuditEvent event) {
        enqueue(new QueuedEvent(event, null));
    }

    @Override
    public void writeSealed(SealedAuditEvent sealed) {
        enqueue(new QueuedEvent(sealed.event(), sealed));
    }

    private void enqueue(QueuedEvent queued) {
        if (!eventQueue.offer(queued)) {
            log.warn("Audit event queue full, dropping event: {}", queued.event().correlationId());
            failedCount.incrementAndGet();
            return;
        }

        // Flush immediately if batch size reached
        if (eventQueue.size() >= batchSize) {
            scheduler.execute(this::flushBatch);
        }
    }

    /**
     * The last committed sealed event of {@code chainId}. Unsealed rows have no
     * chain columns and are ignored. Reads the durable state, which is what a
     * restarted writer must resume from.
     */
    @Override
    public Optional<ChainHead> findHead(String chainId) {
        Objects.requireNonNull(chainId, "chainId");
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(CHAIN_HEAD_SQL)) {
            stmt.setString(1, chainId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new ChainHead(rs.getLong(1), rs.getString(2)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read audit chain head for " + chainId, e);
        }
    }

    private synchronized boolean flushBatch() {
        List<QueuedEvent> batch = new ArrayList<>(batchSize);
        eventQueue.drainTo(batch, batchSize);

        if (batch.isEmpty()) {
            return true;
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);

            try (PreparedStatement stmt = conn.prepareStatement(INSERT_SQL)) {
                try {
                    List<QueuedEvent> bound = new ArrayList<>(batch.size());
                    for (QueuedEvent queued : batch) {
                        try {
                            setParameters(stmt, queued);
                            stmt.addBatch();
                            bound.add(queued);
                        } catch (RuntimeException e) {
                            // Reject only this event so one malformed event cannot stop the rest
                            reject(queued.event(), e);
                        }
                    }

                    int written = insertBound(conn, stmt, bound);
                    writtenCount.addAndGet(written);
                    log.debug("Flushed {} audit events to database", written);
                } catch (SQLException e) {
                    conn.rollback();
                    throw e;
                }
            }

            return true;

        } catch (SQLException e) {
            log.error("Failed to flush audit batch: {}", e.getMessage());

            // Re-queue failed events (best effort); those that do not fit are counted as failed
            int dropped = 0;
            for (QueuedEvent queued : batch) {
                if (!eventQueue.offer(queued)) {
                    failedCount.incrementAndGet();
                    dropped++;
                }
            }
            if (dropped > 0) {
                log.warn("Audit queue full while re-queueing failed batch, dropped {} events", dropped);
            }

            return false;
        }
    }

    /**
     * Runs the batch. If the database rejects it on a data or constraint error, the transaction is
     * rolled back and each event is retried on its own, so only the violating events are rejected.
     */
    private int insertBound(Connection conn, PreparedStatement stmt, List<QueuedEvent> bound) throws SQLException {
        try {
            int[] results = stmt.executeBatch();
            conn.commit();
            return countWritten(results);
        } catch (SQLException e) {
            if (!isDataError(e)) {
                throw e;
            }
            log.warn("Batch of {} audit events rejected by database, retrying individually: {}",
                bound.size(), e.getMessage());
            conn.rollback();
            return insertIndividually(conn, stmt, bound);
        }
    }

    private int insertIndividually(Connection conn, PreparedStatement stmt, List<QueuedEvent> events)
        throws SQLException {
        stmt.clearBatch();
        int written = 0;
        for (QueuedEvent queued : events) {
            Savepoint savepoint = conn.setSavepoint();
            try {
                setParameters(stmt, queued);
                stmt.executeUpdate();
                written++;
            } catch (SQLException e) {
                if (!isDataError(e)) {
                    throw e;
                }
                conn.rollback(savepoint);
                reject(queued.event(), e);
            }
        }
        conn.commit();
        return written;
    }

    private int countWritten(int[] results) {
        int written = 0;
        for (int result : results) {
            if (result >= 0 || result == PreparedStatement.SUCCESS_NO_INFO) {
                written++;
            }
        }
        return written;
    }

    /** SQLSTATE class 22 (data exception) and 23 (integrity constraint violation) mean this event is bad. */
    private static boolean isDataError(SQLException e) {
        String state = e.getSQLState();
        return state != null && (state.startsWith("22") || state.startsWith("23"));
    }

    private void reject(AuditEvent event, Exception e) {
        failedCount.incrementAndGet();
        log.error("Rejected audit event {}: {}", event.eventId(), e.toString());
    }

    private void setParameters(PreparedStatement stmt, QueuedEvent queued) throws SQLException {
        AuditEvent event = queued.event();
        SealedAuditEvent sealed = queued.sealed();
        int i = 1;
        stmt.setString(i++, event.eventId());
        stmt.setString(i++, event.correlationId());
        stmt.setString(i++, event.type().name());
        stmt.setTimestamp(i++, Timestamp.from(event.timestamp()));
        stmt.setString(i++, event.userId());
        stmt.setString(i++, getDetailString(event, "agentId"));
        stmt.setString(i++, getDetailString(event, "modelId"));
        stmt.setString(i++, event.resource());
        stmt.setString(i++, truncate(getDetailString(event, "input"), 1000));
        stmt.setString(i++, truncate(getDetailString(event, "output"), 1000));
        stmt.setString(i++, event.outcome() != null ? event.outcome().name() : null);
        stmt.setObject(i++, getDetailLong(event, "durationMs"));
        stmt.setObject(i++, getDetailInt(event, "tokenCount"));
        stmt.setObject(i++, getDetailDouble(event, "cost"));
        stmt.setString(i++, getDetailString(event, "policyDecision"));
        stmt.setString(i++, getDetailString(event, "policyViolations"));
        stmt.setString(i++, getDetailString(event, "lei"));
        stmt.setString(i++, getDetailString(event, "purposeCode"));
        stmt.setObject(i++, getDetailBoolean(event, "consentGranted"));
        stmt.setObject(i++, getDetailBoolean(event, "killSwitchActive"));
        stmt.setString(i++, serializeDetails(event));
        stmt.setString(i++, getDetailString(event, "sourceIp"));
        stmt.setString(i++, getDetailString(event, "userAgent"));

        stmt.setString(i++, tenantId);
        stmt.setString(i++, jurisdiction);
        if (sealed == null) {
            stmt.setNull(i++, Types.VARCHAR);   // chain_id
            stmt.setNull(i++, Types.BIGINT);    // chain_index
            stmt.setNull(i++, Types.VARCHAR);   // prev_hash
            stmt.setNull(i++, Types.VARCHAR);   // event_hash
            stmt.setNull(i++, Types.VARCHAR);   // signature
            stmt.setNull(i++, Types.VARCHAR);   // key_id
            stmt.setNull(i++, Types.VARCHAR);   // event_json
            return;
        }
        stmt.setString(i++, sealed.chainId());
        stmt.setLong(i++, sealed.chainIndex());
        stmt.setString(i++, sealed.previousEventHash());
        stmt.setString(i++, sealed.eventHash());
        stmt.setString(i++, sealed.signature().orElse(null));
        stmt.setString(i++, sealed.keyId().isBlank() ? null : sealed.keyId());
        stmt.setString(i++, CanonicalAuditJson.string(event));
    }

    private String getDetailString(AuditEvent event, String key) {
        if (event.details() == null) return null;
        Object value = event.details().get(key);
        return value != null ? value.toString() : null;
    }

    private Long getDetailLong(AuditEvent event, String key) {
        if (event.details() == null) return null;
        Object value = event.details().get(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        return null;
    }

    private Integer getDetailInt(AuditEvent event, String key) {
        if (event.details() == null) return null;
        Object value = event.details().get(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        return null;
    }

    private Double getDetailDouble(AuditEvent event, String key) {
        if (event.details() == null) return null;
        Object value = event.details().get(key);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        return null;
    }

    private Boolean getDetailBoolean(AuditEvent event, String key) {
        if (event.details() == null) return null;
        Object value = event.details().get(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return null;
    }

    private String serializeDetails(AuditEvent event) {
        if (event.details() == null || event.details().isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(event.details());
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    public long getWrittenCount() {
        return writtenCount.get();
    }

    public long getFailedCount() {
        return failedCount.get();
    }

    public int getQueueSize() {
        return eventQueue.size();
    }

    @Override
    public void close() {
        log.info("Closing database audit sink: flushing remaining events");
        scheduler.shutdown();
        try {
            scheduler.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // Final flush: keep draining batches while the database accepts them.
        // A failed batch is re-queued, so stop instead of looping forever.
        while (!eventQueue.isEmpty() && flushBatch()) {
            // keep flushing until the queue is empty
        }

        // Anything still queued when close returns can no longer be written, so count it as failed.
        int leftInQueue = eventQueue.size();
        if (leftInQueue > 0) {
            failedCount.addAndGet(leftInQueue);
            log.warn("Database audit sink closed with {} events left in the queue", leftInQueue);
        }

        log.info("Database audit sink closed: written={}, failed={}",
            writtenCount.get(), failedCount.get());
    }

    /** A queued audit event and, when the logger sealed it, its chain artefacts. */
    private record QueuedEvent(AuditEvent event, SealedAuditEvent sealed) {
        QueuedEvent {
            Objects.requireNonNull(event, "event");
        }
    }
}
