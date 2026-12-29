package group.esploro.regulus.privacy.filter;

import group.esploro.regulus.privacy.patterns.PiiCatalogue;
import group.esploro.regulus.privacy.model.RedactionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Privacy filter that detects and redacts PII using regex patterns.
 * Supports common UK financial services PII patterns.
 */
public class PiiPatternFilter implements PrivacyFilter {

    private static final Logger log = LoggerFactory.getLogger(PiiPatternFilter.class);

    private final List<PiiPattern> patterns;

    public PiiPatternFilter() {
        this.patterns = buildDefaultPatterns();
    }

    public PiiPatternFilter(List<PiiPattern> customPatterns) {
        this.patterns = new ArrayList<>(customPatterns);
    }

    @Override
    public String getName() {
        return "pii-pattern";
    }

    /** The patterns this filter applies, in order, as an unmodifiable list. */
    public List<PiiPattern> patterns() {
        return List.copyOf(patterns);
    }

    @Override
    public RedactionResult redact(String content) {
        if (content == null || content.isBlank()) {
            return RedactionResult.unchanged(content);
        }

        String redactedContent = content;
        StringBuilder buffer = null;
        List<RedactionResult.RedactedField> redactedFields = new ArrayList<>();
        Map<String, Object> metadata = new HashMap<>();

        for (PiiPattern piiPattern : patterns) {
            Matcher matcher = piiPattern.pattern().matcher(redactedContent);
            boolean changed = false;

            while (matcher.find()) {
                if (!piiPattern.accepts(matcher.group())) {
                    continue;
                }
                String replacement = piiPattern.replacement();
                if (buffer == null) {
                    buffer = new StringBuilder(content.length());
                }
                matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
                changed = true;

                redactedFields.add(new RedactionResult.RedactedField(
                    piiPattern.name(),
                    piiPattern.fieldType(),
                    replacement
                ));

                log.debug("Redacted PII pattern '{}' at position {}-{}",
                    piiPattern.name(), matcher.start(), matcher.end());
            }
            // Later rules see earlier replacements. Only materialise a pass that changed the text.
            if (changed) {
                matcher.appendTail(buffer);
                redactedContent = buffer.toString();
                buffer.setLength(0);
            }
        }

        metadata.put("patternsChecked", patterns.size());
        metadata.put("originalLength", content.length());
        metadata.put("redactedLength", redactedContent.length());

        return RedactionResult.builder()
            .redactedContent(redactedContent)
            .redactedFields(redactedFields)
            .metadata(metadata)
            .build();
    }

    @Override
    public boolean supports(String contentType) {
        // PII patterns work on any text content
        return true;
    }

    @Override
    public int getPriority() {
        return 50; // Run after JSON-specific filters
    }

    private List<PiiPattern> buildDefaultPatterns() {
        return PiiCatalogue.filterDefaults().stream()
            .map(entry -> new PiiPattern(
                entry.name(),
                entry.fieldType(),
                entry.pattern(),
                entry.mask(),
                entry.validator()))
            .toList();
    }

    /**
     * A PII rule. When {@code validator} is set, a regex match is only redacted
     * if the validator accepts the matched text.
     */
    public record PiiPattern(
        String name,
        String fieldType,
        Pattern pattern,
        String replacement,
        Predicate<String> validator
    ) {

        public PiiPattern(String name, String fieldType, Pattern pattern, String replacement) {
            this(name, fieldType, pattern, replacement, null);
        }

        boolean accepts(String match) {
            return validator == null || validator.test(match);
        }
    }
}
