package group.esploro.regulus.adk.plugins;

import java.util.Map;

/**
 * Text after redaction and how many matches of each pattern were replaced.
 *
 * @param text   the redacted text
 * @param counts matches replaced, by pattern name (for example {@code NINO -> 1})
 */
public record RedactionResult(String text, Map<String, Integer> counts) {

    public RedactionResult {
        counts = counts == null ? Map.of() : Map.copyOf(counts);
    }

    public int total() {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    public boolean changed() {
        return total() > 0;
    }
}
