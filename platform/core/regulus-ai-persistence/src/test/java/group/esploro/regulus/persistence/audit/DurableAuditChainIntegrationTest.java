package group.esploro.regulus.persistence.audit;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.AuditLogger;
import group.esploro.regulus.observability.audit.integrity.ChainHead;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.JdbcAuditChainReader;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import group.esploro.regulus.observability.audit.sink.DatabaseAuditSink;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        jdbcTemplate.execute("TRUNCATE TABLE audit_events");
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
