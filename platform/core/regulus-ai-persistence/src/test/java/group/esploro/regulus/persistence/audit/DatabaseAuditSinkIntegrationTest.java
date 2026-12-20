
package group.esploro.regulus.persistence.audit;

import group.esploro.regulus.observability.audit.sink.DatabaseAuditSink;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLimits;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import org.flywaydb.core.Flyway;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
public class DatabaseAuditSinkIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("audit_test")
                    .withUsername("test")
                    .withPassword("test");

    private static DataSource dataSource;
    private static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void setUp() {

        DriverManagerDataSource ds = new DriverManagerDataSource();

        ds.setDriverClassName("org.postgresql.Driver");
        ds.setUrl(postgres.getJdbcUrl());
        ds.setUsername(postgres.getUsername());
        ds.setPassword(postgres.getPassword());

        dataSource = ds;
        jdbcTemplate = new JdbcTemplate(dataSource);

        Flyway.configure()
                .dataSource(dataSource)
                .load()
                .migrate();
    }

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE TABLE audit_events");
    }

    @Test
    void auditEventsTableShouldExist() {

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events",
                Integer.class
        );

        assertEquals(0, count);
    }

    @Test
    void writesSingleEvent() {

        DatabaseAuditSink sink =
                new DatabaseAuditSink(dataSource, 10, 60_000);

        AuditEvent event = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .build();

        sink.write(event);
        sink.close();

        assertEquals(1, sink.getWrittenCount());

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events",
                Integer.class
        );

        assertEquals(1, count);
    }

    @Test
    void writesAllColumns() {

        DatabaseAuditSink sink =
                new DatabaseAuditSink(dataSource, 10, 60_000);

        Instant timestamp = Instant.parse("2026-01-15T10:15:30Z");

        Map<String, Object> details = Map.ofEntries(
                Map.entry("agentId", "agent-123"),
                Map.entry("modelId", "gpt-4"),
                Map.entry("input", "Test input"),
                Map.entry("output", "Test output"),
                Map.entry("durationMs", 1500L),
                Map.entry("tokenCount", 250),
                Map.entry("cost", 0.05),
                Map.entry("policyDecision", "ALLOW"),
                Map.entry("policyViolations", "NONE"),
                Map.entry("lei", "LEI-123"),
                Map.entry("purposeCode", "TEST"),
                Map.entry("consentGranted", true),
                Map.entry("killSwitchActive", false),
                Map.entry("sourceIp", "127.0.0.1"),
                Map.entry("userAgent", "IntegrationTest")
        );

        AuditEvent event = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .timestamp(timestamp)
                .userId("user-123")
                .resource("test-tool")
                .details(details)
                .build();

        sink.write(event);
        sink.close();

        assertEquals(1, sink.getWrittenCount());

        Map<String, Object> row =
                jdbcTemplate.queryForMap("SELECT * FROM audit_events");

        // id
        assertNotNull(row.get("id"));
        assertDoesNotThrow(() ->
                UUID.fromString(row.get("id").toString()));

        // Basic event fields
        assertEquals(event.correlationId(), row.get("correlation_id"));
        assertEquals("LLM_CALL", row.get("event_type"));
        assertEquals(Timestamp.from(timestamp), row.get("timestamp"));
        assertEquals("user-123", row.get("user_id"));

        // Details
        assertEquals("agent-123", row.get("agent_id"));
        assertEquals("gpt-4", row.get("model_id"));
        assertEquals("test-tool", row.get("tool_name"));
        assertEquals("Test input", row.get("input_summary"));
        assertEquals("Test output", row.get("output_summary"));

        // Outcome
        assertEquals("SUCCESS", row.get("outcome"));

        // Numeric fields
        assertEquals(
                1500L,
                ((Number) row.get("duration_ms")).longValue()
        );

        assertEquals(
                250,
                ((Number) row.get("token_count")).intValue()
        );

        assertEquals(
                0,
                new BigDecimal("0.05").compareTo(
                        (BigDecimal) row.get("estimated_cost"))
        );

        // Policy fields
        assertEquals("ALLOW", row.get("policy_decision"));
        assertEquals("NONE", row.get("policy_violations"));
        assertEquals("LEI-123", row.get("lei"));
        assertEquals("TEST", row.get("purpose_code"));

        // Boolean fields
        assertEquals(true, row.get("consent_granted"));
        assertEquals(false, row.get("kill_switch_active"));

        // Metadata
        String metadata = (String) row.get("metadata_json");

        assertNotNull(metadata);
        assertTrue(metadata.contains("agentId"));
        assertTrue(metadata.contains("modelId"));
        assertTrue(metadata.contains("consentGranted"));

        // Network fields
        assertEquals("127.0.0.1", row.get("source_ip"));
        assertEquals("IntegrationTest", row.get("user_agent"));

        // Automatically generated by PostgreSQL
        assertNotNull(row.get("created_at"));
    }

    @Test
    void rejectsEventWithNullCorrelationId() {

        DatabaseAuditSink sink =
                new DatabaseAuditSink(dataSource, 10, 60_000);

        AuditEvent firstEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .build();

        AuditEvent invalidEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(null)
                .build();

        AuditEvent lastEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .build();

        String firstId = firstEvent.correlationId();
        String lastId = lastEvent.correlationId();

        sink.write(firstEvent);
        sink.write(invalidEvent);
        sink.write(lastEvent);

        sink.close();

        // Two valid events must be written.
        assertEquals(2, sink.getWrittenCount());

        // The invalid event must be counted exactly once.
        assertEquals(1, sink.getFailedCount());

        // Only the two valid events must exist in the database.
        List<String> correlationIds = jdbcTemplate.queryForList(
                "SELECT correlation_id FROM audit_events",
                String.class
        );

        assertEquals(2, correlationIds.size());

        Set<String> persistedIds = Set.copyOf(correlationIds);

        assertEquals(Set.of(firstId, lastId), persistedIds);
    }

    @Test
    void rejectsEventWithTooLongUserAgent() {

        DatabaseAuditSink sink =
                new DatabaseAuditSink(dataSource, 10, 60_000);

        AuditEvent firstEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .build();

        AuditEvent invalidEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .details(Map.of(
                        "userAgent", "x".repeat(201)
                ))
                .build();

        AuditEvent lastEvent = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId(UUID.randomUUID().toString())
                .build();

        String firstId = firstEvent.correlationId();
        String lastId = lastEvent.correlationId();

        sink.write(firstEvent);
        sink.write(invalidEvent);
        sink.write(lastEvent);

        sink.close();

        // Two valid events must be written.
        assertEquals(2, sink.getWrittenCount());

        // The invalid event must be counted exactly once.
        assertEquals(1, sink.getFailedCount());

        // Only the two valid events must exist in the database.
        List<String> correlationIds = jdbcTemplate.queryForList(
                "SELECT correlation_id FROM audit_events",
                String.class
        );

        assertEquals(2, correlationIds.size());

        Set<String> persistedIds = Set.copyOf(correlationIds);

        assertEquals(Set.of(firstId, lastId), persistedIds);
    }

    @Test
    void closeDrainsAllQueuedEvents() throws InterruptedException {

        FailingDataSource failingDataSource = new FailingDataSource(
                postgres.getJdbcUrl(),
                postgres.getUsername(),
                postgres.getPassword()
        );

        DatabaseAuditSink sink =
                new DatabaseAuditSink(failingDataSource, 10, 60_000);

        failingDataSource.setFailConnections(true);

        for (int i = 0; i < 25; i++) {
            sink.write(AuditEvent.builder()
                    .type(AuditEvent.EventType.LLM_CALL)
                    .correlationId(UUID.randomUUID().toString())
                    .build());
        }

        // Let the pending asynchronous flushes fail while the database is down,
        // so all 25 events are still queued when close() runs.
        long lastFailed = -1;
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            long failed = sink.getFailedCount();
            if (sink.getQueueSize() == 25 && failed > 0 && failed == lastFailed) {
                break;
            }
            lastFailed = failed;
            Thread.sleep(50);
        }

        failingDataSource.setFailConnections(false);

        sink.close();

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events",
                Integer.class
        );

        assertEquals(25, count);
    }

    private static class FailingDataSource extends DriverManagerDataSource {

        private volatile boolean failConnections;

        FailingDataSource(String url, String username, String password) {
            setDriverClassName("org.postgresql.Driver");
            setUrl(url);
            setUsername(username);
            setPassword(password);
        }

        void setFailConnections(boolean failConnections) {
            this.failConnections = failConnections;
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (failConnections) {
                throw new SQLException("database down");
            }
            return super.getConnection();
        }
    }

    @Test
    void usesEventIdAsRowId() {

        DatabaseAuditSink sink =
                new DatabaseAuditSink(dataSource, 10, 60_000);

        // Fixed literal so the test does not depend on generated ids.
        String eventId = "0f8fad5b-d9cb-469f-a165-70867728950e";

        AuditEvent event = AuditEvent.builder()
                .eventId(eventId)
                .type(AuditEvent.EventType.LLM_CALL)
                .correlationId("correlation-fixed-id")
                .build();

        sink.write(event);
        sink.close();

        assertEquals(1, sink.getWrittenCount());

        String rowId = jdbcTemplate.queryForObject(
                "SELECT id FROM audit_events",
                String.class
        );

        assertEquals(eventId, rowId);
    }

    @Test
    void auditLimitsMatchTheSchemaColumnSizes() {
        Map<String, Integer> actualColumns = new HashMap<>();
        jdbcTemplate.query(
                "SELECT column_name, character_maximum_length " +
                "FROM information_schema.columns " +
                "WHERE table_schema = current_schema() AND table_name = 'audit_events'",
                rs -> {
                    int length = rs.getInt("character_maximum_length");
                    actualColumns.put(
                            rs.getString("column_name"),
                            rs.wasNull() ? null : length
                    );
                }
        );

        Map<String, Integer> expected = Map.ofEntries(
                Map.entry("id", AuditLimits.EVENT_ID),
                Map.entry("correlation_id", AuditLimits.CORRELATION_ID),
                Map.entry("user_id", AuditLimits.USER_ID),
                Map.entry("agent_id", AuditLimits.AGENT_ID),
                Map.entry("model_id", AuditLimits.MODEL_ID),
                Map.entry("tool_name", AuditLimits.TOOL_NAME),
                Map.entry("policy_decision", AuditLimits.POLICY_DECISION),
                Map.entry("lei", AuditLimits.LEI),
                Map.entry("purpose_code", AuditLimits.PURPOSE_CODE),
                Map.entry("source_ip", AuditLimits.SOURCE_IP),
                Map.entry("user_agent", AuditLimits.USER_AGENT)
        );

        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            String column = entry.getKey();
            assertTrue(
                    actualColumns.containsKey(column),
                    "Missing column in audit_events: " + column
            );
            assertEquals(
                    entry.getValue(),
                    actualColumns.get(column),
                    "audit_events." + column + " size does not match AuditLimits"
            );
        }
    }
}



