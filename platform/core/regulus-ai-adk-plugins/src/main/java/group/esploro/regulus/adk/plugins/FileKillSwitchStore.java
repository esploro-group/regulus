package group.esploro.regulus.adk.plugins;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Kill-switch state kept in a JSON file, so an active switch (and a pending deactivation
 * request) survives a process restart. Turning a switch off after a restart still needs the
 * dual-control request and confirmation.
 *
 * <p>The whole state is rewritten on every change: written to a temporary file in the same
 * directory, flushed, then moved over the old file, so a crash leaves either the old or the
 * new state, never a half-written file.
 *
 * <p>Failure handling is fail-closed:
 * <ul>
 *   <li>{@link #open} throws if the file exists but cannot be read or parsed, so a caller can
 *       refuse to start rather than start with every switch off.</li>
 *   <li>{@link #activate} takes effect in this process even if the write fails (the exception
 *       still reaches the caller).</li>
 *   <li>A deactivation request or confirmation is written first and applied only once the
 *       write succeeded.</li>
 * </ul>
 *
 * <p>One process should own a file. The store does not lock the file against other writers.
 */
public final class FileKillSwitchStore implements KillSwitchStore {

    static final int FORMAT_VERSION = 1;

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final Path file;
    private final Object lock = new Object();
    private final Clock clock;
    private volatile Map<String, ScopeState> states;

    private FileKillSwitchStore(Path file, Map<String, ScopeState> states, Clock clock) {
        this.file = file;
        this.states = states;
        this.clock = clock;
    }

    /**
     * Opens the store at {@code file}, loading any saved state. A missing file starts with every
     * switch off and is created (with its parent directories) so a path that cannot be written
     * fails here, at start-up, rather than at the first activation.
     *
     * @throws UncheckedIOException if the file cannot be read, parsed or created
     */
    public static FileKillSwitchStore open(Path file) {
        return open(file, Clock.systemUTC());
    }

    /** As {@link #open(Path)}, taking activation times from {@code clock} (for tests). */
    static FileKillSwitchStore open(Path file, Clock clock) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(clock, "clock");
        Path abs = file.toAbsolutePath();
        Map<String, ScopeState> loaded = new TreeMap<>();
        if (Files.exists(abs)) {
            StateFile parsed;
            try {
                parsed = JSON.readValue(abs.toFile(), StateFile.class);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read kill-switch store " + abs + ": " + e.getMessage(), e);
            }
            if (parsed == null || parsed.scopes() == null) {
                throw new UncheckedIOException(new IOException(
                        "Cannot read kill-switch store " + abs + ": no \"scopes\" object"));
            }
            if (parsed.version() != FORMAT_VERSION) {
                throw new UncheckedIOException(new IOException("Cannot read kill-switch store " + abs
                        + ": unsupported version " + parsed.version() + " (expected " + FORMAT_VERSION + ")"));
            }
            parsed.scopes().forEach((scope, s) -> {
                if (s != null && s.active()) loaded.put(scope, s);
            });
        }
        FileKillSwitchStore store = new FileKillSwitchStore(abs, loaded, clock);
        if (!Files.exists(abs)) {
            try {
                Path parent = abs.getParent();
                if (parent != null) Files.createDirectories(parent);
                store.write(loaded);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot create kill-switch store " + abs + ": " + e.getMessage(), e);
            }
        }
        return store;
    }

    /** The absolute path of the backing file. */
    public Path file() {
        return file;
    }

    @Override
    public boolean isActive(String scope) {
        ScopeState s = states.get(scope);
        return s != null && s.active();
    }

    @Override
    public Optional<KillSwitchStatus> status(String scope) {
        ScopeState s = states.get(scope);
        if (s == null || !s.active()) return Optional.empty();
        return Optional.of(new KillSwitchStatus(scope, s.activatedBy(), s.activationReason(), s.activatedAt()));
    }

    /** Whether a deactivation request for {@code scope} is waiting for a second operator. */
    public boolean isDeactivationPending(String scope) {
        ScopeState s = states.get(scope);
        return s != null && s.active() && s.pendingDeactivateBy() != null;
    }

    @Override
    public void activate(String scope, String operator, String reason) {
        synchronized (lock) {
            Map<String, ScopeState> next = new TreeMap<>(states);
            next.put(scope, new ScopeState(true, operator, reason, Instant.now(clock), null, null));
            // Activation takes effect even if the write fails: stopping the agent matters more.
            states = next;
            persist(next);
        }
    }

    @Override
    public boolean requestDeactivate(String scope, String operator, String reason) {
        synchronized (lock) {
            ScopeState current = states.get(scope);
            if (current == null || !current.active()) return true;
            Map<String, ScopeState> next = new TreeMap<>(states);
            next.put(scope, new ScopeState(true, current.activatedBy(), current.activationReason(),
                    current.activatedAt(), operator, reason));
            persist(next);
            states = next;
            return false;
        }
    }

    @Override
    public void confirmDeactivate(String scope, String confirmingOperator) {
        synchronized (lock) {
            ScopeState current = states.get(scope);
            if (current == null || !current.active()) return;
            if (current.pendingDeactivateBy() == null) {
                throw new IllegalStateException("No pending deactivation request for " + scope);
            }
            if (current.pendingDeactivateBy().equals(confirmingOperator)) {
                throw new IllegalStateException("Confirming operator must differ from requester");
            }
            Map<String, ScopeState> next = new TreeMap<>(states);
            next.remove(scope);
            persist(next);
            states = next;
        }
    }

    private void persist(Map<String, ScopeState> next) {
        try {
            write(next);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write kill-switch store " + file + ": " + e.getMessage(), e);
        }
    }

    private void write(Map<String, ScopeState> next) throws IOException {
        Path dir = file.getParent() != null ? file.getParent() : Path.of(".");
        Path tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try {
            byte[] bytes = JSON.writeValueAsBytes(new StateFile(FORMAT_VERSION, next));
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) ch.write(buf);
                ch.force(true);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public String toString() {
        return "FileKillSwitchStore[" + file + "]";
    }

    /** On-disk layout: {@code {"version":1,"scopes":{"<scope>":{...}}}}. */
    record StateFile(int version, Map<String, ScopeState> scopes) {}

    record ScopeState(boolean active, String activatedBy, String activationReason, Instant activatedAt,
                      String pendingDeactivateBy, String pendingDeactivateReason) {}
}
