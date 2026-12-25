package group.esploro.regulus.langchain4j;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.InputGuardrail;
import dev.langchain4j.guardrail.InputGuardrailResult;
import group.esploro.regulus.privacy.filter.PiiPatternFilter;

import java.util.Objects;

/**
 * LangChain4j {@link InputGuardrail} that applies regulus PII redaction to a user message before
 * the model sees it.
 *
 * <p>Attach with {@code AiServices.builder(...).inputGuardrails(new RegulusRedactionInputGuardrail())}.
 * The default filter covers the standard {@link PiiPatternFilter} patterns plus NHS Numbers.
 * A custom filter can be injected; redaction failures always return {@code fatal(...)} so an
 * unredacted message never reaches the model. Failure messages and logs never contain message
 * text or PII.
 */
public final class RegulusRedactionInputGuardrail implements InputGuardrail {

    private static final String REDACTION_FAILED = "Regulus PII redaction failed; user message blocked";

    private final PiiPatternFilter filter;

    /** Creates a guardrail with the standard regulus patterns plus NHS Number detection. */
    public RegulusRedactionInputGuardrail() {
        this(GuardrailRedaction.defaultFilter());
    }

    /** Creates a guardrail with a caller-supplied pattern filter. */
    public RegulusRedactionInputGuardrail(PiiPatternFilter filter) {
        this.filter = Objects.requireNonNull(filter, "filter");
    }

    @Override
    public InputGuardrailResult validate(UserMessage userMessage) {
        // Multiple contents may include text parts we would not inspect; refuse rather than risk a leak.
        if (userMessage == null || !userMessage.hasSingleText()) {
            return fatal(REDACTION_FAILED);
        }
        GuardrailRedaction.Result result = GuardrailRedaction.redact(filter, userMessage.singleText());
        return switch (result.outcome()) {
            case UNCHANGED -> success();
            case REDACTED -> successWith(result.text());
            case FAILED -> fatal(REDACTION_FAILED);
        };
    }
}
