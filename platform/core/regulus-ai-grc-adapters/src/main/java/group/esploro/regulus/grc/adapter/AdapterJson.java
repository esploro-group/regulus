package group.esploro.regulus.grc.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.UncheckedIOException;

/**
 * Shared ObjectMapper config for GRC adapters. Centralised here so every
 * vendor adapter serialises {@link java.time.Instant} the same way
 * (ISO-8601 string, not epoch millis).
 */
final class AdapterJson {

    private AdapterJson() {}

    static ObjectMapper mapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /** Serialises a request payload; a non-serialisable row is a programming error, not a delivery failure. */
    static byte[] toJson(ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException("Cannot serialise GRC evidence payload", e);
        }
    }
}
