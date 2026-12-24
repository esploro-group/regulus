package group.esploro.regulus.benchmarks;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.SampleTime)
@Measurement(time = 1)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
public class AuditBenchmark {
    private HashChainAuditChain chain;
    private AuditEvent event;

    @Setup(Level.Iteration)
    public void prepare() {
        event = AuditEvent.builder()
                .eventId("event-42")
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("request-42")
                .userId("user-1")
                .agentId("claims")
                .operation("llm.call")
                .resource("test-model")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message("Completed claims triage")
                .details(Map.of("tokens", 256, "purpose", "claims-triage"))
                .metadata(Map.of("region", "europe-west2"))
                .build();
        var probe = new HashChainAuditChain();
        if (!probe.verify(List.of(probe.append(event), probe.append(event)))) {
            throw new IllegalStateException("Synthetic audit chain failed verification");
        }
        // Only the head and next index survive each append. Never collect the sealed events.
        chain = new HashChainAuditChain();
    }

    @Benchmark
    @Threads(1)
    public SealedAuditEvent append1() {
        return chain.append(event);
    }

    @Benchmark
    @Threads(8)
    public SealedAuditEvent append8() {
        return chain.append(event);
    }

    @Benchmark
    @Threads(32)
    public SealedAuditEvent append32() {
        return chain.append(event);
    }
}
