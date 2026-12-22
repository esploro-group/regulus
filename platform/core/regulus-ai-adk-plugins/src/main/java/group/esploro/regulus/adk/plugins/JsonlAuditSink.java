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
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;

/**
 * Writes one {@link SealedAuditEvent} per line, the format {@code regulus audit verify} reads.
 * Each line is flushed before {@link #emitSealed} returns.
 *
 * <p>If the file already has content, the sink reads its last sealed event and reports it through
 * {@link #lastSealed()}, so an {@link AuditTrail} built on this sink continues the same chain and
 * {@code regulus audit verify} checks the whole history across restarts as one chain. If the last
 * line is cut off (for example by a crash mid-write) or is not a sealed event, the sink refuses to
 * open rather than silently starting a new chain over the existing records.
 */
final class JsonlAuditSink implements AuditSink, AutoCloseable {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(new Jdk8Module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    private static final int READ_CHUNK = 8192;

    private final BufferedWriter out;
    private final SealedAuditEvent lastSealed;

    JsonlAuditSink(Path file) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            this.lastSealed = Files.exists(file) ? readLastSealed(file) : null;
            this.out = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot open audit file " + file, e);
        }
    }

    @Override
    public Optional<SealedAuditEvent> lastSealed() {
        return Optional.ofNullable(lastSealed);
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

    /**
     * Returns the last sealed event in {@code file}, or {@code null} when the file holds no events.
     * Only the end of the file is read, so start-up time does not grow with the size of the log.
     */
    static SealedAuditEvent readLastSealed(Path file) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size == 0) {
                return null;
            }
            // Every event is written with a trailing line break, so a file that does not end in one
            // was cut off mid-write.
            if (read(channel, size - 1, 1)[0] != '\n') {
                throw refuse(file, "the last line is incomplete (no line ending)");
            }
            byte[] tail = new byte[0];
            long position = size;
            while (position > 0) {
                int length = (int) Math.min(READ_CHUNK, position);
                position -= length;
                tail = prepend(read(channel, position, length), tail);
                // Line breaks are single bytes in UTF-8, so splitting the decoded tail on them is safe
                // even if the chunk boundary falls inside a multi-byte character before the last line.
                String text = new String(tail, StandardCharsets.UTF_8).stripTrailing();
                int lineStart = text.lastIndexOf('\n') + 1;
                if (text.isEmpty() && position > 0) {
                    continue;
                }
                if (lineStart > 0 || position == 0) {
                    String last = text.substring(lineStart).strip();
                    return last.isEmpty() ? null : parse(file, last);
                }
            }
            return null;
        }
    }

    private static SealedAuditEvent parse(Path file, String line) {
        SealedAuditEvent sealed;
        try {
            sealed = MAPPER.readValue(line, SealedAuditEvent.class);
        } catch (IOException | RuntimeException e) {
            throw refuse(file, "the last line is not a valid sealed audit event: " + e.getMessage());
        }
        if (sealed == null || sealed.event() == null) {
            throw refuse(file, "the last line is not a sealed audit event");
        }
        return sealed;
    }

    private static IllegalStateException refuse(Path file, String reason) {
        return new IllegalStateException("Cannot continue the audit chain in " + file + ": " + reason
                + ". Refusing to start a new chain over existing records; repair the file or move it"
                + " aside, then restart.");
    }

    private static byte[] read(SeekableByteChannel channel, long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        channel.position(position);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                throw new IOException("Unexpected end of file while reading the audit file");
            }
        }
        return buffer.array();
    }

    private static byte[] prepend(byte[] head, byte[] rest) {
        byte[] joined = new byte[head.length + rest.length];
        System.arraycopy(head, 0, joined, 0, head.length);
        System.arraycopy(rest, 0, joined, head.length, rest.length);
        return joined;
    }
}
