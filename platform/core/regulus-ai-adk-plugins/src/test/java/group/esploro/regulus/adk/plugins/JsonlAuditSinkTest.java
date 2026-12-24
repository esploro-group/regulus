package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.observability.audit.AuditEvent;
import group.esploro.regulus.observability.audit.integrity.HashChainAuditChain;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonlAuditSinkTest {

    @TempDir
    Path dir;

    @Test
    void aRestartContinuesTheChainInTheSameFile() throws Exception {
        Path file = dir.resolve("audit.jsonl");

        recordAndClose(file, "first", "second");
        recordAndClose(file, "third", "fourth");

        List<SealedAuditEvent> chain = readChain(file);
        assertThat(chain).extracting(s -> s.event().message())
                .containsExactly("first", "second", "third", "fourth");
        assertThat(chain).extracting(SealedAuditEvent::chainIndex).containsExactly(0L, 1L, 2L, 3L);
        assertThat(chain.get(2).previousEventHash()).isEqualTo(chain.get(1).eventHash());
        // The check `regulus audit verify` runs: the whole history verifies as one chain.
        assertThat(new HashChainAuditChain().firstFailure(chain)).isEmpty();
        // No rotated copy is left next to the file.
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files).containsExactly(file);
        }
    }

    @Test
    void aNewOrEmptyFileStartsAtTheGenesisHash() throws Exception {
        Path empty = Files.createFile(dir.resolve("empty.jsonl"));

        recordAndClose(empty, "only");
        recordAndClose(dir.resolve("new.jsonl"), "only");

        for (Path file : List.of(empty, dir.resolve("new.jsonl"))) {
            SealedAuditEvent first = readChain(file).get(0);
            assertThat(first.chainIndex()).isZero();
            assertThat(first.previousEventHash()).isEqualTo(HashChainAuditChain.GENESIS_HASH);
        }
    }

    @Test
    void removingRecordsFromTheResumedFileBreaksVerification() throws Exception {
        Path file = dir.resolve("audit.jsonl");
        recordAndClose(file, "first", "second");
        recordAndClose(file, "third", "fourth");
        List<String> lines = Files.readAllLines(file);

        Path withoutFirst = dir.resolve("without-first.jsonl");
        Files.write(withoutFirst, lines.subList(1, lines.size()));
        Path withoutMiddle = dir.resolve("without-middle.jsonl");
        Files.write(withoutMiddle, List.of(lines.get(0), lines.get(1), lines.get(3)));

        assertThat(new HashChainAuditChain().firstFailure(readChain(withoutFirst))).isPresent();
        assertThat(new HashChainAuditChain().firstFailure(readChain(withoutMiddle))).isPresent();
    }

    @Test
    void refusesToOpenWhenTheLastLineIsCutOff() throws Exception {
        Path file = dir.resolve("audit.jsonl");
        recordAndClose(file, "first", "second");
        String complete = Files.readString(file);
        String lastLine = Files.readAllLines(file).get(1);
        // Simulate a crash in the middle of writing a third event.
        Files.writeString(file, complete + lastLine.substring(0, lastLine.length() / 2));
        String before = Files.readString(file);

        assertThatThrownBy(() -> AuditSink.jsonl(file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incomplete")
                .hasMessageContaining("Refusing to start a new chain");
        // The existing records are left untouched for an operator to repair.
        assertThat(Files.readString(file)).isEqualTo(before);
    }

    @Test
    void refusesToOpenWhenTheLastLineIsNotJson() throws Exception {
        Path file = dir.resolve("audit.jsonl");
        recordAndClose(file, "first");
        Files.writeString(file, "not json at all\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        assertThatThrownBy(() -> AuditSink.jsonl(file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a valid sealed audit event");
    }

    @Test
    void refusesToOpenWhenTheLastLineIsJsonButNotASealedEvent() throws Exception {
        Path file = dir.resolve("audit.jsonl");
        Files.writeString(file, "{\"hello\":\"world\"}\n");

        assertThatThrownBy(() -> AuditSink.jsonl(file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to start a new chain");
    }

    private static void recordAndClose(Path file, String... messages) throws Exception {
        AuditSink sink = AuditSink.jsonl(file);
        AuditTrail trail = new AuditTrail(sink);
        for (String message : messages) {
            trail.record(event(message));
        }
        ((AutoCloseable) sink).close();
    }

    private static List<SealedAuditEvent> readChain(Path file) throws IOException {
        List<SealedAuditEvent> chain = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (!line.isBlank()) {
                chain.add(JsonlAuditSink.MAPPER.readValue(line, SealedAuditEvent.class));
            }
        }
        return chain;
    }

    private static AuditEvent event(String message) {
        return AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-12-22T10:00:00Z"))
                .correlationId("corr-" + message)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-2.5-flash")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message(message)
                .build();
    }
}
