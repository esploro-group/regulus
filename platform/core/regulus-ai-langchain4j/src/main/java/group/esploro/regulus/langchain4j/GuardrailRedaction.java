package group.esploro.regulus.langchain4j;

import group.esploro.regulus.privacy.filter.PiiPatternFilter;
import group.esploro.regulus.privacy.filter.PiiPatternFilter.PiiPattern;
import group.esploro.regulus.privacy.model.RedactionResult;
import group.esploro.regulus.privacy.patterns.PiiCatalogue;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared redaction step for the LangChain4j guardrails.
 *
 * <p>Fail closed: any exception or missing content from the filter is reported as
 * {@link Outcome#FAILED}, never as an unchanged pass-through. Nothing from the input text,
 * the redacted text, or the exception is logged, so PII cannot reach logs or audit events.
 */
final class GuardrailRedaction {

    private GuardrailRedaction() {
    }

    enum Outcome {
        UNCHANGED, REDACTED, FAILED
    }

    record Result(Outcome outcome, String text) {
        static Result unchanged(String text) {
            return new Result(Outcome.UNCHANGED, text);
        }

        static Result redacted(String text) {
            return new Result(Outcome.REDACTED, text);
        }

        static Result failed() {
            return new Result(Outcome.FAILED, null);
        }
    }

    /**
     * The standard {@link PiiPatternFilter} patterns plus NHS Number detection (modulus-11
     * validated), matching the ADK privacy plugin's built-in patterns.
     */
    static PiiPatternFilter defaultFilter() {
        PiiPatternFilter standard = new PiiPatternFilter();
        List<PiiPattern> patterns = new ArrayList<>(standard.patterns());
        PiiCatalogue.Entry nhs = PiiCatalogue.of(PiiCatalogue.Identifier.NHS_NUMBER);
        patterns.add(new PiiPattern(
                nhs.name(), nhs.fieldType(), nhs.pattern(), nhs.mask(), nhs.validator()));
        return new PiiPatternFilter(patterns);
    }

    static Result redact(PiiPatternFilter filter, String text) {
        try {
            if (text == null) {
                return Result.failed();
            }
            RedactionResult result = filter.redact(text);
            if (result == null || result.redactedContent() == null) {
                return Result.failed();
            }
            return result.hasRedactions()
                    ? Result.redacted(result.redactedContent())
                    : Result.unchanged(text);
        } catch (RuntimeException failure) {
            // Deliberately do not log the text or the exception: either may contain PII.
            return Result.failed();
        }
    }
}
