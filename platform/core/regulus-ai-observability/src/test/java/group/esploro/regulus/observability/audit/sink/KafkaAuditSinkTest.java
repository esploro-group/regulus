package group.esploro.regulus.observability.audit.sink;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class KafkaAuditSinkTest {

    private final ObjectMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(new Jdk8Module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Test
    void sealedEventIsPublishedAsSealedJsonKeyedByChain() throws Exception {
        KafkaProducer<String, String> producer = mock(KafkaProducer.class);
        KafkaAuditSink sink = new KafkaAuditSink(config(), producer);
        SealedAuditEvent sealed = new HashChainAuditChain("writer-a", null).append(event("a"));

        sink.writeSealed(sealed);

        ProducerRecord<String, String> record = capturedRecord(producer);
        assertThat(record.topic()).isEqualTo("regulus.audit.events");
        assertThat(record.key()).isEqualTo("writer-a");
        assertThat(mapper.readValue(record.value(), SealedAuditEvent.class)).isEqualTo(sealed);
        assertThat(header(record, "chain-id")).isEqualTo("writer-a");
        assertThat(header(record, "chain-index")).isEqualTo("0");
        assertThat(header(record, "prev-hash")).isEqualTo(HashChainAuditChain.GENESIS_HASH);
        assertThat(header(record, "event-hash")).isEqualTo(sealed.eventHash());
        assertThat(record.headers().lastHeader("signature")).isNull();
        assertThat(record.headers().lastHeader("key-id")).isNull();
    }

    @Test
    void plainEventKeepsCorrelationKeyAndNoChainHeaders() throws Exception {
        KafkaProducer<String, String> producer = mock(KafkaProducer.class);
        KafkaAuditSink sink = new KafkaAuditSink(config(), producer);

        sink.write(event("a"));

        ProducerRecord<String, String> record = capturedRecord(producer);
        assertThat(record.key()).isEqualTo("corr-a");
        assertThat(mapper.readValue(record.value(), AuditEvent.class).message()).isEqualTo("a");
        assertThat(record.headers().lastHeader("chain-id")).isNull();
        assertThat(header(record, "event-type")).isEqualTo("LLM_CALL");
    }

    @SuppressWarnings("unchecked")
    private static ProducerRecord<String, String> capturedRecord(KafkaProducer<String, String> producer) {
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(producer).send(captor.capture(), any());
        return captor.getValue();
    }

    private static String header(ProducerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        assertThat(header).as("header %s", name).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private static KafkaAuditSink.KafkaAuditSinkConfig config() {
        KafkaAuditSink.KafkaAuditSinkConfig config = new KafkaAuditSink.KafkaAuditSinkConfig();
        config.setTopic("regulus.audit.events");
        config.setDlqTopic("regulus.audit.events.dlq");
        return config;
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
