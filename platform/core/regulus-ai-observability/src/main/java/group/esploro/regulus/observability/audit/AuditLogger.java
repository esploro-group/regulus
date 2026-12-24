package group.esploro.regulus.observability.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.observability.audit.integrity.AuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Central audit logging service for compliance events.
 * Supports multiple audit sinks (log, Kafka, database). When an
 * {@link AuditChain} is configured, every event is sealed into a
 * {@link SealedAuditEvent} before fan-out so sinks persist the tamper-evident
 * form. When no chain is configured, behaviour is identical to the
 * pre-integrity implementation.
 */
public class AuditLogger {

    private static final Logger log = LoggerFactory.getLogger(AuditLogger.class);
    private static final Logger auditLog = LoggerFactory.getLogger("AUDIT");

    /** MDC key the inbound authentication filters set to the authenticated caller. */
    public static final String MDC_AUTH_SUBJECT = "authSubject";
    /** MDC key the API key filter sets to the id of the key that authenticated the request. */
    public static final String MDC_API_KEY_ID = "apiKeyId";
    /** Metadata key under which the API key id is recorded on audit events. */
    public static final String METADATA_API_KEY_ID = "apiKeyId";

    private final ObjectMapper objectMapper;
    private final List<AuditSink> sinks;
    private final List<RejectionHandler> rejectionHandlers;
    private final Optional<AuditChain> chain;

    public AuditLogger() {
        this(null);
    }

    public AuditLogger(AuditChain chain) {
        this.objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .registerModule(new Jdk8Module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.sinks = new CopyOnWriteArrayList<>();
        this.rejectionHandlers = new CopyOnWriteArrayList<>();
        this.chain = Optional.ofNullable(chain);

        // Always log to structured logger
        sinks.add(new LoggingAuditSink());
    }

    public void addSink(AuditSink sink) {
        sinks.add(sink);
        log.info("Added audit sink: {}", sink.getClass().getSimpleName());
    }

    public void addRejectionHandler(RejectionHandler handler) {
        rejectionHandlers.add(handler);
        log.info("Added rejection handler: {}", handler.getClass().getSimpleName());
    }

    public Optional<AuditChain> chain() {
        return chain;
    }

    /**
     * Log an audit event to all configured sinks. When an {@link AuditChain}
     * is configured, the event is sealed first so each sink sees the same
     * tamper-evident wrapper via {@link AuditSink#writeSealed(SealedAuditEvent)}.
     */
    public void log(AuditEvent incoming) {
        AuditEvent event = withAuthenticatedCaller(incoming);
        Optional<String> rejection = rejectionReason(event);
        if (rejection.isPresent()) {
            String reason = rejection.get();
            log.error("Rejecting invalid audit event: eventId={}, reason={}",
                event == null ? null : event.eventId(), reason);
            if (event != null) {
                for (RejectionHandler handler : rejectionHandlers) {
                    try {
                        handler.onRejected(event, reason);
                    } catch (Exception e) {
                        log.error("Failed to deliver rejected audit event to handler {}: {}",
                            handler.getClass().getSimpleName(), e.getMessage());
                    }
                }
            }
            return;
        }
        SealedAuditEvent sealed = chain.map(c -> c.append(event)).orElse(null);
        for (AuditSink sink : sinks) {
            try {
                if (sealed != null) {
                    sink.writeSealed(sealed);
                } else {
                    sink.write(event);
                }
            } catch (Exception e) {
                log.error("Failed to write audit event to sink {}: {}",
                    sink.getClass().getSimpleName(), e.getMessage());
            }
        }
    }

    /**
     * Log an LLM call event.
     */
    public void logLlmCall(String correlationId, String userId, String model,
                           String provider, int inputTokens, int outputTokens,
                           long durationMs, boolean success) {
        log(AuditEvent.builder()
            .type(AuditEvent.EventType.LLM_CALL)
            .correlationId(correlationId)
            .userId(userId)
            .operation("llm.call")
            .resource(model)
            .outcome(success ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE)
            .details(java.util.Map.of(
                "provider", provider,
                "inputTokens", inputTokens,
                "outputTokens", outputTokens,
                "durationMs", durationMs
            ))
            .build());
    }

    /**
     * Log a policy violation event.
     */
    public void logPolicyViolation(String correlationId, String userId,
                                    String policyName, String violationType,
                                    String message) {
        log(AuditEvent.builder()
            .type(AuditEvent.EventType.POLICY_VIOLATION)
            .correlationId(correlationId)
            .userId(userId)
            .operation("policy.evaluate")
            .resource(policyName)
            .outcome(AuditEvent.Outcome.BLOCKED)
            .message(message)
            .details(java.util.Map.of(
                "violationType", violationType
            ))
            .build());
    }

    /**
     * Log a kill switch activation event.
     */
    public void logKillSwitchActivation(String correlationId, String activatedBy,
                                         String scope, String reason) {
        log(AuditEvent.builder()
            .type(AuditEvent.EventType.KILL_SWITCH_ACTIVATED)
            .correlationId(correlationId)
            .userId(activatedBy)
            .operation("killswitch.activate")
            .resource(scope)
            .outcome(AuditEvent.Outcome.SUCCESS)
            .message(reason)
            .build());
    }

    /**
     * Fills in the caller from the MDC that the inbound authentication filters set: a missing
     * {@code userId} becomes {@value #MDC_AUTH_SUBJECT} (for API-key callers {@code api-key:<id>}),
     * and the key id is added to the metadata as {@value #METADATA_API_KEY_ID}. Values the event
     * already carries are kept. The API key itself is never in the MDC.
     */
    static AuditEvent withAuthenticatedCaller(AuditEvent event) {
        if (event == null) {
            return null;
        }
        String subject = MDC.get(MDC_AUTH_SUBJECT);
        String apiKeyId = MDC.get(MDC_API_KEY_ID);
        boolean fillUser = event.userId() == null && subject != null;
        boolean addKeyId = apiKeyId != null
            && (event.metadata() == null || !event.metadata().containsKey(METADATA_API_KEY_ID));
        if (!fillUser && !addKeyId) {
            return event;
        }
        Map<String, String> metadata = event.metadata();
        if (addKeyId) {
            metadata = new LinkedHashMap<>(event.metadata() == null ? Map.of() : event.metadata());
            metadata.put(METADATA_API_KEY_ID, apiKeyId);
            metadata = Collections.unmodifiableMap(metadata);
        }
        return new AuditEvent(event.eventId(), event.type(), event.timestamp(), event.correlationId(),
            fillUser ? subject : event.userId(), event.agentId(), event.operation(), event.resource(),
            event.outcome(), event.message(), event.details(), metadata);
    }

    private static Optional<String> rejectionReason(AuditEvent event) {
        if (event == null) {
            return Optional.of("event is null");
        }
        if (event.eventId() == null) {
            return Optional.of("eventId is missing");
        }
        if (event.correlationId() == null) {
            return Optional.of("correlationId is missing");
        }
        if (event.type() == null) {
            return Optional.of("type is missing");
        }
        if (event.timestamp() == null) {
            return Optional.of("timestamp is missing");
        }
        return overLimit("eventId", event.eventId(), AuditLimits.EVENT_ID)
            .or(() -> overLimit("correlationId", event.correlationId(), AuditLimits.CORRELATION_ID))
            .or(() -> overLimit("userId", event.userId(), AuditLimits.USER_ID))
            .or(() -> overLimit("resource", event.resource(), AuditLimits.TOOL_NAME))
            .or(() -> overLimit("agentId", detail(event, "agentId"), AuditLimits.AGENT_ID))
            .or(() -> overLimit("modelId", detail(event, "modelId"), AuditLimits.MODEL_ID))
            .or(() -> overLimit("policyDecision", detail(event, "policyDecision"), AuditLimits.POLICY_DECISION))
            .or(() -> overLimit("lei", detail(event, "lei"), AuditLimits.LEI))
            .or(() -> overLimit("purposeCode", detail(event, "purposeCode"), AuditLimits.PURPOSE_CODE))
            .or(() -> overLimit("sourceIp", detail(event, "sourceIp"), AuditLimits.SOURCE_IP))
            .or(() -> overLimit("userAgent", detail(event, "userAgent"), AuditLimits.USER_AGENT));
    }

    private static Optional<String> overLimit(String field, String value, int max) {
        if (!tooLong(value, max)) {
            return Optional.empty();
        }
        int length = value.codePointCount(0, value.length());
        return Optional.of(field + " has " + length + " characters, limit is " + max);
    }

    private static String detail(AuditEvent event, String key) {
        if (event.details() == null) {
            return null;
        }
        Object value = event.details().get(key);
        return value == null ? null : value.toString();
    }

    private static boolean tooLong(String value, int max) {
        return value != null && value.codePointCount(0, value.length()) > max;
    }

    /**
     * Audit sink interface for pluggable audit destinations. Sinks that want
     * to surface chain metadata should override {@link #writeSealed} —
     * the default delegates to {@link #write(AuditEvent)} so existing sinks
     * keep working when integrity is enabled.
     */
    public interface AuditSink {
        void write(AuditEvent event);

        default void writeSealed(SealedAuditEvent sealed) {
            write(sealed.event());
        }
    }

    /**
     * Handler for audit events rejected before reaching any sink. The reason
     * names the failed check, so a handler can persist or alert on the
     * rejected event without the logger knowing where it is stored. Handlers
     * are not called for a null event, since there is nothing to persist.
     */
    @FunctionalInterface
    public interface RejectionHandler {
        void onRejected(AuditEvent event, String reason);
    }

    /**
     * Default logging sink that writes to structured logger. When integrity
     * is enabled, the sealed wrapper (hash + chain index) is serialised so
     * the log line itself is the offline-verifiable record.
     */
    private class LoggingAuditSink implements AuditSink {
        @Override
        public void write(AuditEvent event) {
            try {
                String json = objectMapper.writeValueAsString(event);
                auditLog.info(json);
            } catch (JsonProcessingException e) {
                log.error("Failed to serialize audit event", e);
                auditLog.info("type={} correlationId={} outcome={}",
                    event.type(), event.correlationId(), event.outcome());
            }
        }

        @Override
        public void writeSealed(SealedAuditEvent sealed) {
            try {
                String json = objectMapper.writeValueAsString(sealed);
                auditLog.info(json);
            } catch (JsonProcessingException e) {
                log.error("Failed to serialize sealed audit event", e);
                write(sealed.event());
            }
        }
    }
}
