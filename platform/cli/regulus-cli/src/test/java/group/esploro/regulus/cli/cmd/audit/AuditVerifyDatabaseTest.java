package group.esploro.regulus.cli.cmd.audit;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.CanonicalAuditJson;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import picocli.CommandLine;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code regulus audit verify --jdbc-url} against a real Postgres table. The
 * table has the chain columns V003 adds to audit_events that
 * {@code JdbcAuditChainReader} reads.
 */
@Testcontainers(disabledWithoutDocker = true)
class AuditVerifyDatabaseTest {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("audit_verify_test")
            .withUsername("test")
            .withPassword("test");

    private Connection connection;

    @BeforeEach
    void setUp() throws Exception {
        connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS audit_events (
                        event_json TEXT,
                        chain_id VARCHAR(128),
                        chain_index BIGINT,
                        prev_hash VARCHAR(64),
                        event_hash VARCHAR(64),
                        signature TEXT,
                        key_id VARCHAR(128)
                    )
                    """);
            stmt.execute("TRUNCATE TABLE audit_events");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        connection.close();
    }

    @Test
    void verifiesChainReadFromPostgres() throws Exception {
        HashChainAuditChain chain = new HashChainAuditChain("writer-a", null);
        insert(chain.append(event("one")));
        insert(chain.append(event("two")));

        int code = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword(),
                "--chain-id", "writer-a");

        assertThat(code).isZero();
    }

    @Test
    void singleChainInTableNeedsNoChainId() throws Exception {
        HashChainAuditChain chain = new HashChainAuditChain("writer-a", null);
        insert(chain.append(event("one")));

        int code = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword());

        assertThat(code).isZero();
    }

    @Test
    void severalChainsRequireChainId() throws Exception {
        insert(new HashChainAuditChain("writer-a", null).append(event("a")));
        insert(new HashChainAuditChain("writer-b", null).append(event("b")));

        int withoutChainId = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword());
        int withChainId = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword(),
                "--chain-id", "writer-b");

        assertThat(withoutChainId).isEqualTo(2);
        assertThat(withChainId).isZero();
    }

    @Test
    void unknownChainIdReturnsTwo() {
        int code = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword(),
                "--chain-id", "missing-chain");

        assertThat(code).isEqualTo(2);
    }

    @Test
    void tamperedEventJsonReturnsOne() throws Exception {
        HashChainAuditChain chain = new HashChainAuditChain("writer-a", null);
        insert(chain.append(event("one")));
        insert(chain.append(event("two")));
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("UPDATE audit_events SET event_json = replace(event_json, 'two', 'tampered') "
                    + "WHERE chain_index = 1");
        }

        int code = verify("--jdbc-url", postgres.getJdbcUrl(),
                "--db-user", postgres.getUsername(),
                "--db-password", postgres.getPassword(),
                "--chain-id", "writer-a");

        assertThat(code).isEqualTo(1);
    }

    @Test
    void unreachableDatabaseReturnsTwo() {
        int code = verify("--jdbc-url", "jdbc:postgresql://127.0.0.1:1/regulus?connectTimeout=1",
                "--db-user", "nobody",
                "--db-password", "nobody");

        assertThat(code).isEqualTo(2);
    }

    private static int verify(String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "verify";
        System.arraycopy(args, 0, command, 1, args.length);
        return new CommandLine(new AuditCommand()).execute(command);
    }

    private void insert(SealedAuditEvent sealed) throws Exception {
        String sql = "INSERT INTO audit_events "
                + "(event_json, chain_id, chain_index, prev_hash, event_hash, signature, key_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, CanonicalAuditJson.string(sealed.event()));
            stmt.setString(2, sealed.chainId());
            stmt.setLong(3, sealed.chainIndex());
            stmt.setString(4, sealed.previousEventHash());
            stmt.setString(5, sealed.eventHash());
            stmt.setString(6, sealed.signature().orElse(null));
            stmt.setString(7, sealed.keyId().isBlank() ? null : sealed.keyId());
            stmt.executeUpdate();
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
