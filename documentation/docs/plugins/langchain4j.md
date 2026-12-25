# LangChain4j redaction guardrails

!!! note "Status: optional LangChain4j integration"
    `regulus-ai-langchain4j` applies regulus PII redaction to LangChain4j AI services through
    the `dev.langchain4j.guardrail` API. It is a separate module from the ADK
    [RegulusPrivacyPlugin](privacy.md); the two do not share an audit trail yet (see "Limits"
    below). See [Project status](../status.md).

!!! warning "Requires LangChain4j 1.x — do not combine with `regulus-ai-llm`"
    This module needs LangChain4j **1.x** (pinned to `1.25.0`), while `regulus-ai-llm` is still
    on `0.35.0`. Do **not** depend on both in the same application: Gradle and Maven resolve a
    single LangChain4j version on the classpath, so one side will break. Upgrading
    `regulus-ai-llm` to 1.x is tracked as a separate issue.

## In one sentence

Two guardrails — one for `UserMessage`, one for `AiMessage` — redact personal data before a
LangChain4j model sees a prompt and before the caller sees its answer, and fail closed if
redaction itself fails.

## Setup

Add `group.esploro:regulus-ai-langchain4j` to your build. The module pins
`dev.langchain4j:langchain4j` and `langchain4j-core` to `1.25.0` (the guardrail API arrived in
`1.1.0`); see the compatibility warning above before adding it alongside `regulus-ai-llm`.

```java
import dev.langchain4j.service.AiServices;
import group.esploro.regulus.langchain4j.RegulusRedactionInputGuardrail;
import group.esploro.regulus.langchain4j.RegulusRedactionOutputGuardrail;

interface Assistant {
    String chat(String userMessage);
}

Assistant assistant = AiServices.builder(Assistant.class)
        .chatModel(chatModel)
        .inputGuardrails(new RegulusRedactionInputGuardrail())
        .outputGuardrails(new RegulusRedactionOutputGuardrail())
        .build();
```

Both guardrails also accept a configured `PiiPatternFilter`:

```java
new RegulusRedactionInputGuardrail(new PiiPatternFilter(customPatterns));
new RegulusRedactionOutputGuardrail(new PiiPatternFilter(customPatterns));
```

The default filter is `PiiPatternFilter`'s standard set (IBAN, NINO, UK sort code, UK bank
account number, payment card, UK phone, email, UK postcode, date of birth, BIC/SWIFT) plus
modulus-11 validated NHS Numbers, matching the ADK privacy plugin's built-in patterns. The
#269 false-positive rules for ordinary capitalised words and compact `yyyyMMdd` dates apply.

## Guarantees

- **Rewrite only when needed**: when nothing matched, the guardrail returns `success()` so
  LangChain4j does not rewrite the message.
- **Fail closed**: if `PiiPatternFilter.redact` throws, returns null content, or a user message
  has multiple content parts that cannot be inspected as one text, the guardrail returns
  `fatal(...)`. Neither the original text nor the redacted text can reach the model or the
  caller. A tool-call-only `AiMessage` (no text) passes unchanged.
- **No values in logs or audit events**: neither guardrail logs message text, PII or redacted
  values; fatal messages are generic and contain no input or output text. This module writes
  no audit events, so redaction counts never appear in an audit chain.

## Limits

Recording redaction counts through regulus's observability hooks is left for a follow-up: the
ADK plugin's `AdkSupport.record` needs an ADK `InvocationContext`, which LangChain4j guardrails
do not have. The guardrails do not annotate `AiServices` interfaces with
`@InputGuardrails` / `@OutputGuardrails` either; use the builder calls above.
