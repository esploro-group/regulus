package group.esploro.regulus.langchain4j;

import group.esploro.regulus.privacy.filter.PiiPatternFilter;
import group.esploro.regulus.privacy.filter.PiiPatternFilter.PiiPattern;
import group.esploro.regulus.privacy.model.RedactionResult;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shared redaction step for the LangChain4j guardrails.
 *
 * <p>Fail closed: any exception or missing content from the filter is reported as
 * {@link Outcome#FAILED}, never as an unchanged pass-through. Nothing from the input text,
 * the redacted text, or the exception is logged, so PII cannot reach logs or audit events.
 */
final class GuardrailRedaction {

    private static final Pattern NHS_NUMBER = Pattern.compile("\\b\\d{3}\\s?\\d{3}\\s?\\d{4}\\b");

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
        patterns.add(new PiiPattern(
                "nhs-number",
                "NATIONAL_ID",
                NHS_NUMBER,
                "[NHS_NUMBER:redacted]",
                GuardrailRedaction::isValidNhsNumber));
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

    /** NHS Number modulus-11 check digit validation (NHS Data Dictionary). */
    private static boolean isValidNhsNumber(String value) {
        if (value == null) {
            return false;
        }
        StringBuilder digits = new StringBuilder(10);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if (c < '0' || c > '9') {
                return false;
            }
            digits.append(c);
        }
        if (digits.length() != 10) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            sum += (digits.charAt(i) - '0') * (10 - i);
        }
        int check = 11 - (sum % 11);
        if (check == 11) {
            check = 0;
        }
        return check != 10 && check == (digits.charAt(9) - '0');
    }
}
