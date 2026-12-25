package group.esploro.regulus.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import group.esploro.regulus.privacy.filter.PiiPatternFilter;

import java.util.Objects;

/**
 * LangChain4j {@link OutputGuardrail} that applies regulus PII redaction to a model answer before
 * it reaches the caller.
 *
 * <p>Attach with {@code AiServices.builder(...).outputGuardrails(new RegulusRedactionOutputGuardrail())}.
 * The default filter covers the standard {@link PiiPatternFilter} patterns plus NHS Numbers.
 * A custom filter can be injected; redaction failures always return {@code fatal(...)} so an
 * unredacted answer never reaches the caller. Failure messages and logs never contain message
 * text or PII.
 */
public final class RegulusRedactionOutputGuardrail implements OutputGuardrail {

    private static final String REDACTION_FAILED = "Regulus PII redaction failed; model answer blocked";

    private final PiiPatternFilter filter;

    /** Creates a guardrail with the standard regulus patterns plus NHS Number detection. */
    public RegulusRedactionOutputGuardrail() {
        this(GuardrailRedaction.defaultFilter());
    }

    /** Creates a guardrail with a caller-supplied pattern filter. */
    public RegulusRedactionOutputGuardrail(PiiPatternFilter filter) {
        this.filter = Objects.requireNonNull(filter, "filter");
    }

    @Override
    public OutputGuardrailResult validate(AiMessage aiMessage) {
        if (aiMessage == null) {
            return fatal(REDACTION_FAILED);
        }
        // A tool-call-only answer has no text to inspect; nothing can be leaked in free text.
        if (aiMessage.text() == null) {
            return success();
        }
        GuardrailRedaction.Result result = GuardrailRedaction.redact(filter, aiMessage.text());
        return switch (result.outcome()) {
            case UNCHANGED -> success();
            case REDACTED -> successWith(aiMessage.withText(result.text()));
            case FAILED -> fatal(REDACTION_FAILED);
        };
    }
}
