package group.esploro.regulus.observability.audit.sink;

import group.esploro.regulus.observability.audit.AuditEvent;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DatabaseAuditSinkTest {

    @Test
    void eventWithoutTypeIsRejectedWithoutLosingTheBatch() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[]{1});

        DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000L);
        // The builder has no default type, so this event has a null type
        sink.write(AuditEvent.builder().correlationId("corr-1").userId("user-1").build());
        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-2")
            .userId("user-2")
            .build());

        assertThatCode(sink::close).doesNotThrowAnyException();

        verify(statement).executeBatch();
        // Only the good event reaches the batch, and its event_type (parameter 3) is bound
        verify(statement, times(1)).addBatch();
        verify(statement).setString(3, "LLM_CALL");
        verify(connection).commit();
        assertThat(sink.getWrittenCount()).isEqualTo(1);
        assertThat(sink.getFailedCount()).isEqualTo(1);
    }

    @Test
    void constraintViolationAtExecuteBatchRejectsOnlyThatEvent() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        // A null correlation_id binds fine and only fails when the database runs the batch (SQLSTATE 23502)
        when(statement.executeBatch()).thenThrow(new BatchUpdateException("null value", "23502", new int[0]));
        when(statement.executeUpdate())
            .thenThrow(new SQLException("null value in column correlation_id", "23502"))
            .thenReturn(1);

        DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000L);
        sink.write(AuditEvent.builder().type(AuditEvent.EventType.LLM_CALL).userId("user-1").build());
        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-2")
            .userId("user-2")
            .build());

        assertThatCode(sink::close).doesNotThrowAnyException();

        // The good event is bound with its own correlation id and committed in the retry
        verify(statement, atLeastOnce()).setString(2, "corr-2");
        verify(connection).rollback();
        verify(connection).commit();
        assertThat(sink.getWrittenCount()).isEqualTo(1);
        assertThat(sink.getFailedCount()).isEqualTo(1);
    }

    @Test
    void closeWithDatabaseDownCountsTheEventsLeftInTheQueue() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("connection refused", "08001"));

        DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 10, 60_000L);
        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-1")
            .userId("user-1")
            .build());
        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-2")
            .userId("user-2")
            .build());
        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-3")
            .userId("user-3")
            .build());

        assertThatCode(sink::close).doesNotThrowAnyException();

        assertThat(sink.getFailedCount()).isEqualTo(3);
        assertThat(sink.getWrittenCount()).isEqualTo(0);
    }

    @Test
    void requeueIntoAFullQueueCountsTheDroppedEvent() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 20_000, 60_000L);
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            for (int i = 0; i < 10_000; i++) {
                sink.write(AuditEvent.builder()
                    .type(AuditEvent.EventType.LLM_CALL)
                    .correlationId("fill-" + i)
                    .userId("user-" + i)
                    .build());
            }
            throw new SQLException("connection refused", "08001");
        });

        sink.write(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId("corr-1")
            .userId("user-1")
            .build());

        assertThatCode(sink::close).doesNotThrowAnyException();

        assertThat(sink.getFailedCount()).isEqualTo(10_001);
        assertThat(sink.getWrittenCount()).isEqualTo(0);
    }
}
