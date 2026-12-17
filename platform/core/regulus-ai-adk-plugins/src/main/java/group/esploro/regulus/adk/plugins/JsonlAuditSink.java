package group.esploro.regulus.adk.plugins;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import group.esploro.regulus.observability.audit.integrity.SealedAuditEvent;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;

/**
 * Writes one {@link SealedAuditEvent} per line, the format {@code regulus audit verify} reads.
 * Each line is flushed before {@link #emitSealed} returns.
 *
 * <p>A new {@link AuditTrail} starts its chain at the genesis hash, so appending to a file from an
 * earlier process would produce a chain that does not verify. If the file already has content it
 * is renamed to {@code <name>.<epoch-millis>} first, and each process writes a chain of its own.
 */
final class JsonlAuditSink implements AuditSink, AutoCloseable {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(new Jdk8Module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    private final BufferedWriter out;

    JsonlAuditSink(Path file) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            if (Files.exists(file) && Files.size(file) > 0) {
                Files.move(file, file.resolveSibling(file.getFileName() + "." + System.currentTimeMillis()));
            }
            this.out = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot open audit file " + file, e);
        }
    }

    @Override
    public synchronized void emitSealed(SealedAuditEvent sealed) {
        try {
            out.write(MAPPER.writeValueAsString(sealed));
            out.newLine();
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("Audit write failed", e);
        }
    }

    @Override
    public void emit(Map<String, Object> event) {
        throw new UnsupportedOperationException(
                "JsonlAuditSink writes sealed events only; record through an AuditTrail");
    }

    @Override
    public synchronized void close() throws IOException {
        out.close();
    }
}
