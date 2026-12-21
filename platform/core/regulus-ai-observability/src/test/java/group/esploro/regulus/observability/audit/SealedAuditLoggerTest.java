package group.esploro.regulus.observability.audit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SealedAuditLoggerTest {

    @Test
    void sealedEventReachesSealedAwareSinkWithChainFields() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        List<SealedAuditEvent> received = new ArrayList<>();
        logger.addSink(new AuditLogger.AuditSink() {
            @Override
            public void write(AuditEvent event) {
                throw new AssertionError("sealed events must go through writeSealed");
            }

            @Override
            public void writeSealed(SealedAuditEvent sealed) {
                received.add(sealed);
            }
        });

        logger.log(event("a"));
        logger.log(event("b"));

        assertThat(received).hasSize(2);
        assertThat(received.get(0).chainId()).isEqualTo("writer-a");
        assertThat(received.get(0).chainIndex()).isZero();
        assertThat(received.get(1).chainIndex()).isEqualTo(1);
        assertThat(received.get(1).previousEventHash()).isEqualTo(received.get(0).eventHash());
    }

    @Test
    void auditLogLineIsSealedJsonWithChainFields() {
        Logger auditLog = (Logger) LoggerFactory.getLogger("AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
            AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
            logger.log(event("a"));

            assertThat(appender.list).hasSize(1);
            String line = appender.list.get(0).getFormattedMessage();
            assertThat(line)
                    .contains("\"chainId\":\"writer-a\"")
                    .contains("\"chainIndex\":0")
                    .contains("\"eventHash\":")
                    .contains("\"signature\":null");
        } finally {
            auditLog.detachAppender(appender);
        }
    }

    @Test
    void eventMissingCorrelationIdIsRejectedBeforeSealing() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        List<SealedAuditEvent> received = new ArrayList<>();
        logger.addSink(new AuditLogger.AuditSink() {
            @Override
            public void write(AuditEvent event) {
                throw new AssertionError("sealed events must go through writeSealed");
            }

            @Override
            public void writeSealed(SealedAuditEvent sealed) {
                received.add(sealed);
            }
        });
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId(null)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("invalid")
                .build();

        logger.log(event("before"));
        logger.log(invalid);
        logger.log(event("after"));

        assertThat(received).hasSize(2);
        assertThat(received.get(0).chainIndex()).isZero();
        assertThat(received.get(1).chainIndex()).isEqualTo(1);
        assertThat(received.get(1).previousEventHash()).isEqualTo(received.get(0).eventHash());
    }

    @Test
    void eventWithOverlongUserAgentIsRejectedBeforeSealing() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        List<SealedAuditEvent> received = new ArrayList<>();
        logger.addSink(new AuditLogger.AuditSink() {
            @Override
            public void write(AuditEvent event) {
                throw new AssertionError("sealed events must go through writeSealed");
            }

            @Override
            public void writeSealed(SealedAuditEvent sealed) {
                received.add(sealed);
            }
        });
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-invalid")
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("invalid")
                .details(Map.of("userAgent", "x".repeat(AuditLimits.USER_AGENT + 1)))
                .build();

        logger.log(event("before"));
        logger.log(invalid);
        logger.log(event("after"));

        assertThat(received).hasSize(2);
        assertThat(received.get(0).chainIndex()).isZero();
        assertThat(received.get(1).chainIndex()).isEqualTo(1);
        assertThat(received.get(1).previousEventHash()).isEqualTo(received.get(0).eventHash());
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

    @Test
    void rejectedEventIsLoggedAtErrorNamingTheFailedCheck() {
        Logger auditLoggerLog = (Logger) LoggerFactory.getLogger(AuditLogger.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLoggerLog.addAppender(appender);
        try {
            AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
            AuditEvent invalid = AuditEvent.builder()
                    .type(AuditEvent.EventType.LLM_CALL)
                    .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                    .correlationId("corr-invalid")
                    .userId("u-1")
                    .operation("llm.call")
                    .resource("gemini-1.5")
                    .outcome(AuditEvent.Outcome.SUCCESS)
                    .message("invalid")
                    .details(Map.of("userAgent", "x".repeat(AuditLimits.USER_AGENT + 1)))
                    .build();

            logger.log(invalid);

            assertThat(appender.list).anySatisfy(logged -> {
                assertThat(logged.getLevel()).isEqualTo(Level.ERROR);
                assertThat(logged.getFormattedMessage())
                        .contains("userAgent")
                        .contains(String.valueOf(AuditLimits.USER_AGENT));
            });
        } finally {
            auditLoggerLog.detachAppender(appender);
        }
    }

    @Test
    void rejectedEventIsDeliveredToRejectionHandlerWithReason() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        List<AuditEvent> rejected = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        logger.addRejectionHandler((event, reason) -> {
            rejected.add(event);
            reasons.add(reason);
        });
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-invalid")
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("invalid")
                .details(Map.of("userAgent", "x".repeat(AuditLimits.USER_AGENT + 1)))
                .build();

        logger.log(invalid);

        assertThat(rejected).hasSize(1);
        assertThat(rejected.get(0)).isSameAs(invalid);
        assertThat(reasons).singleElement().asString()
                .contains("userAgent")
                .contains(String.valueOf(AuditLimits.USER_AGENT + 1))
                .contains(String.valueOf(AuditLimits.USER_AGENT));
    }

    @Test
    void nullEventIsNotDeliveredToRejectionHandlers() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        List<AuditEvent> rejected = new ArrayList<>();
        logger.addRejectionHandler((event, reason) -> rejected.add(event));

        logger.log(null);

        assertThat(rejected).isEmpty();
    }

    @Test
    void failingRejectionHandlerDoesNotStopLaterHandlers() {
        AuditLogger logger = new AuditLogger(new HashChainAuditChain("writer-a", null));
        logger.addRejectionHandler((event, reason) -> {
            throw new RuntimeException("db down");
        });
        List<AuditEvent> received = new ArrayList<>();
        logger.addRejectionHandler((event, reason) -> received.add(event));
        AuditEvent invalid = AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-invalid")
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("invalid")
                .details(Map.of("userAgent", "x".repeat(AuditLimits.USER_AGENT + 1)))
                .build();

        logger.log(invalid);

        assertThat(received).containsExactly(invalid);
    }
}
