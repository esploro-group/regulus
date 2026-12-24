package group.esploro.regulus.persistence.audit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLimits;
import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.observability.audit.integrity.ChainHead;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.JdbcAuditChainReader;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import group.esploro.regulus.observability.audit.sink.DatabaseAuditSink;
import group.esploro.regulus.observability.audit.sink.DatabaseRejectionHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Durable audit chain against a real Postgres: sealed rows keep their chain
 * artefacts, a restarted writer resumes the chain, two writers keep independent
 * chains, and audit_events rejects UPDATE and DELETE.
 */
@Testcontainers
class DurableAuditChainIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("audit_chain_test")
            .withUsername("test")
            .withPassword("test");

    private static DataSource dataSource;
    private static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void migrateDatabase() {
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
        jdbcTemplate.execute("TRUNCATE TABLE audit_events, audit_dead_letters");
    }

    @Test
    void sealedEventsKeepChainFieldsAndVerifyFromPostgres() throws SQLException {
        writeThroughSink("writer-a", "first", "second", "third");

        List<SealedAuditEvent> stored = readChain("writer-a");
        assertThat(stored).hasSize(3);
        assertThat(stored).extracting(SealedAuditEvent::chainIndex).containsExactly(0L, 1L, 2L);
        assertThat(stored).extracting(SealedAuditEvent::chainId).containsOnly("writer-a");
        assertThat(new HashChainAuditChain().verify(stored)).isTrue();

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT tenant_id, jurisdiction, chain_id, chain_index, prev_hash, event_hash, event_json "
                        + "FROM audit_events WHERE chain_index = 0");
        assertThat(row.get("tenant_id")).isEqualTo("default");
        assertThat(row.get("jurisdiction")).isNull();
        assertThat(row.get("chain_id")).isEqualTo("writer-a");
        assertThat(row.get("prev_hash")).isEqualTo(HashChainAuditChain.GENESIS_HASH);
        assertThat(row.get("event_hash")).isEqualTo(stored.get(0).eventHash());
        assertThat((String) row.get("event_json")).contains("\"message\":\"first\"");
    }

    @Test
    void tenantAndJurisdictionAreStored() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        try (DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000, "tenant-1", "GB")) {
            logger.addSink(sink);
            logger.log(event("one"));
        }

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT tenant_id, jurisdiction FROM audit_events");
        assertThat(row.get("tenant_id")).isEqualTo("tenant-1");
        assertThat(row.get("jurisdiction")).isEqualTo("GB");
    }

    @Test
    void plainEventsLeaveChainColumnsNullAndAreNotPartOfAChain() throws SQLException {
        try (DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000)) {
            sink.write(event("unsealed"));
        }

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT chain_id, chain_index, event_json FROM audit_events");
        assertThat(row.get("chain_id")).isNull();
        assertThat(row.get("chain_index")).isNull();
        assertThat(row.get("event_json")).isNull();
        assertThat(listChains()).isEmpty();
    }

    @Test
    void restartedWriterContinuesTheExistingChain() throws SQLException {
        writeThroughSink("writer-a", "one", "two");

        DatabaseAuditSink restartedSink = new DatabaseAuditSink(dataSource, 10, 60_000);
        ChainHead head = restartedSink.findHead("writer-a").orElseThrow();
        assertThat(head.chainIndex()).isEqualTo(1L);

        HashChainAuditChain resumed = new HashChainAuditChain("writer-a", head, null);
        AuditLogger logger = new AuditLogger(resumed);
        try (restartedSink) {
            logger.addSink(restartedSink);
            logger.log(event("three"));
        }

        List<SealedAuditEvent> stored = readChain("writer-a");
        assertThat(stored).extracting(SealedAuditEvent::chainIndex).containsExactly(0L, 1L, 2L);
        assertThat(stored.get(2).previousEventHash()).isEqualTo(stored.get(1).eventHash());
        assertThat(new HashChainAuditChain().verify(stored)).isTrue();
    }

    @Test
    void twoWritersKeepIndependentChainsThatBothVerify() throws SQLException {
        writeThroughSink("writer-a", "a1", "a2");
        writeThroughSink("writer-b", "b1", "b2", "b3");

        assertThat(listChains()).containsExactly("writer-a", "writer-b");
        for (String chainId : listChains()) {
            List<SealedAuditEvent> stored = readChain(chainId);
            assertThat(stored).isNotEmpty();
            assertThat(new HashChainAuditChain().verify(stored)).isTrue();
        }
        assertThat(readChain("writer-a")).hasSize(2);
        assertThat(readChain("writer-b")).hasSize(3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT chain_id) FROM audit_events", Integer.class)).isEqualTo(2);
    }

    @Test
    void updateAndDeleteOnAuditEventsAreRejected() {
        writeThroughSink("writer-a", "one");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_events SET outcome = 'FAILURE'"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM audit_events"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_events", Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectedEventIsDeadLetteredWithoutPayloadWhileValidEventsVerify() throws SQLException {
        String secretUserAgent = "SECRET-" + "x".repeat(AuditLimits.USER_AGENT + 1 - "SECRET-".length());
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-invalid")
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("invalid")
                .details(Map.of("userAgent", secretUserAgent))
                .build();

        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        try (DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000)) {
            logger.addSink(sink);
            logger.addRejectionHandler(new DatabaseRejectionHandler(dataSource, "default"));
            logger.log(event("before"));
            logger.log(invalid);
            logger.log(event("after"));
        }

        List<SealedAuditEvent> stored = readChain("writer-a");
        assertThat(stored).hasSize(2);
        assertThat(stored).extracting(SealedAuditEvent::chainIndex).containsExactly(0L, 1L);
        assertThat(new HashChainAuditChain().verify(stored)).isTrue();

        List<Map<String, Object>> deadLetters =
                jdbcTemplate.queryForList("SELECT * FROM audit_dead_letters");
        assertThat(deadLetters).hasSize(1);
        Map<String, Object> row = deadLetters.get(0);
        assertThat(row.get("event_id")).isEqualTo(invalid.eventId());
        assertThat(row.get("error_class")).isEqualTo("validation");
        assertThat((String) row.get("error_message"))
                .contains("userAgent")
                .contains("201");
        assertThat((String) row.get("event_hash")).matches("[0-9a-f]{64}");
        assertThat(row.toString()).doesNotContain("SECRET");
    }

    @Test
    void overlongCorrelationIdIsDeadLetteredTruncatedTo256() {
        String longCorrelationId = "c".repeat(300);
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId(longCorrelationId)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("overlong correlation id")
                .build();

        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        logger.addRejectionHandler(new DatabaseRejectionHandler(dataSource, "default"));
        logger.log(invalid);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT correlation_id, error_message, event_hash FROM audit_dead_letters");
        assertThat((String) row.get("correlation_id"))
                .hasSize(256)
                .isEqualTo(longCorrelationId.substring(0, 256));
        assertThat((String) row.get("error_message"))
                .contains("correlationId")
                .contains("300");
        assertThat((String) row.get("event_hash")).matches("[0-9a-f]{64}");
    }

    @Test
    void deadLetteredEventIncrementsTheCounter() {
        String longCorrelationId = "c".repeat(300);
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId(longCorrelationId)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("overlong correlation id")
                .build();

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        logger.addRejectionHandler(new DatabaseRejectionHandler(dataSource, "default", registry));
        logger.log(invalid);

        assertThat(registry.counter("regulus.audit.dead_lettered").count()).isEqualTo(1.0);
    }

    @Test
    void failedInsertDoesNotIncrementTheCounter() throws SQLException {
        DataSource failingDataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(failingDataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeUpdate()).thenThrow(new SQLException("down"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DatabaseRejectionHandler handler = new DatabaseRejectionHandler(failingDataSource, "default", registry);

        assertThatThrownBy(() -> handler.onRejected(event("failed"), "userAgent has 201 characters, limit is 200"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(registry.counter("regulus.audit.dead_lettered").count()).isEqualTo(0.0);
    }

    @Test
    void deadLetteredEventIsLoggedAsWarn() {
        String longCorrelationId = "c".repeat(300);
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId(longCorrelationId)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("overlong correlation id")
                .build();

        Logger rejectionLoggerLog = (Logger) LoggerFactory.getLogger(DatabaseRejectionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rejectionLoggerLog.addAppender(appender);
        try {
            AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
            logger.addRejectionHandler(new DatabaseRejectionHandler(dataSource, "default"));
            logger.log(invalid);

            assertThat(appender.list).hasSize(1);
            ILoggingEvent logged = appender.list.get(0);
            assertThat(logged.getLevel()).isEqualTo(Level.WARN);
            assertThat(logged.getFormattedMessage())
                    .contains(invalid.eventId())
                    .contains("correlationId")
                    .doesNotContain(longCorrelationId);
        } finally {
            rejectionLoggerLog.detachAppender(appender);
        }
    }

    private static void writeThroughSink(String chainId, String... messages) {
        HashChainAuditChain chain = new HashChainAuditChain(chainId, null);
        AuditLogger logger = new AuditLogger(chain);
        try (DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000)) {
            logger.addSink(sink);
            for (String message : messages) {
                logger.log(event(message));
            }
        }
    }

    private static List<String> listChains() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            return JdbcAuditChainReader.listChains(connection);
        }
    }

    private static List<SealedAuditEvent> readChain(String chainId) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            List<SealedAuditEvent> events = JdbcAuditChainReader.readChain(connection, chainId);
            assertThat(events.stream().map(SealedAuditEvent::signature))
                    .containsOnly(Optional.empty());
            return events;
        }
    }

    private static AuditEvent event(String message) {
        return AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-" + message)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message(message)
                .build();
    }
}
