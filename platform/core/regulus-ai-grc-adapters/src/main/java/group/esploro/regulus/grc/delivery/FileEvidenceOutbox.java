package group.esploro.regulus.grc.delivery;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;
import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * File-backed {@link EvidenceOutbox} for deployments without a database.
 *
 * <p>Layout under the root directory:
 * <pre>
 *   pending/&lt;id&gt;.json      evidence not yet acknowledged
 *   dead-letter/&lt;id&gt;.json   evidence the retry layer gave up on, with the reason
 * </pre>
 * Each file is written to a temporary sibling and atomically moved into place, so a crash never
 * leaves a half-written entry. The id starts with the store time in epoch milliseconds, so listing
 * the directory in name order yields oldest-first.
 */
@Slf4j
public final class FileEvidenceOutbox implements EvidenceOutbox {

    private static final String JSON = ".json";

    private final Path pendingDir;
    private final Path deadLetterDir;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    public FileEvidenceOutbox(Path root) {
        this(root, Clock.systemUTC());
    }

    public FileEvidenceOutbox(Path root, Clock clock) {
        this.pendingDir = root.resolve("pending");
        this.deadLetterDir = root.resolve("dead-letter");
        this.clock = clock;
        io(() -> Files.createDirectories(pendingDir), "Cannot create outbox at " + root);
        io(() -> Files.createDirectories(deadLetterDir), "Cannot create outbox at " + root);
    }

    @Override
    public String store(GrcEvidenceEnvelope envelope) {
        String id = String.format("%013d-%s", clock.millis(), UUID.randomUUID());
        write(pendingDir.resolve(id + JSON), new PendingRecord(envelope, 0, null));
        return id;
    }

    @Override
    public List<OutboxEntry> pending() {
        return jsonFiles(pendingDir).stream()
                .map(file -> {
                    PendingRecord record = read(file, PendingRecord.class);
                    return new OutboxEntry(idOf(file), record.envelope(), record.attempts(), record.nextAttemptAt());
                })
                .toList();
    }

    @Override
    public void reschedule(String id, int attempts, Instant nextAttemptAt) {
        Path file = pendingDir.resolve(id + JSON);
        PendingRecord current = read(file, PendingRecord.class);
        write(file, new PendingRecord(current.envelope(), attempts, nextAttemptAt));
    }

    @Override
    public void markDelivered(String id) {
        io(() -> Files.deleteIfExists(pendingDir.resolve(id + JSON)),
                "Cannot remove delivered outbox entry " + id);
    }

    @Override
    public void markDeadLettered(String id, int attempts, String reason) {
        Path pendingFile = pendingDir.resolve(id + JSON);
        if (!Files.exists(pendingFile)) {
            return;
        }
        PendingRecord current = read(pendingFile, PendingRecord.class);
        write(deadLetterDir.resolve(id + JSON), new DeadRecord(current.envelope(), attempts, reason));
        io(() -> Files.delete(pendingFile), "Cannot remove dead-lettered outbox entry " + id);
        log.warn("Moved outbox entry {} to dead-letter: {}", id, reason);
    }

    @Override
    public List<DeadLetter> deadLetters() {
        return jsonFiles(deadLetterDir).stream()
                .map(file -> {
                    DeadRecord record = read(file, DeadRecord.class);
                    OutboxEntry entry = new OutboxEntry(idOf(file), record.envelope(), record.attempts(), null);
                    return new DeadLetter(entry, record.reason());
                })
                .toList();
    }

    /** The outbox ids are millisecond-prefixed, so listing in name order is time order. */
    private static List<Path> jsonFiles(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(path -> path.getFileName().toString().endsWith(JSON))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list outbox directory " + dir, e);
        }
    }

    private static String idOf(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - JSON.length());
    }

    private <T> T read(Path file, Class<T> type) {
        return call(() -> mapper.readValue(file.toFile(), type), "Corrupt or unreadable outbox entry " + file);
    }

    private void write(Path file, Object record) {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        io(() -> {
            mapper.writeValue(tmp.toFile(), record);
            moveIntoPlace(tmp, file);
        }, "Cannot write outbox entry " + file);
    }

    private static void moveIntoPlace(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException notAtomic) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Runs an IO side effect, wrapping {@link IOException} as {@link UncheckedIOException}. */
    private static void io(IoRun action, String failureMessage) {
        try {
            action.run();
        } catch (IOException e) {
            throw new UncheckedIOException(failureMessage, e);
        }
    }

    private static <T> T call(IoCall<T> action, String failureMessage) {
        try {
            return action.call();
        } catch (IOException e) {
            throw new UncheckedIOException(failureMessage, e);
        }
    }

    @FunctionalInterface
    private interface IoRun {
        void run() throws IOException;
    }

    @FunctionalInterface
    private interface IoCall<T> {
        T call() throws IOException;
    }

    private record PendingRecord(GrcEvidenceEnvelope envelope, int attempts, Instant nextAttemptAt) {
    }

    private record DeadRecord(GrcEvidenceEnvelope envelope, int attempts, String reason) {
    }
}
