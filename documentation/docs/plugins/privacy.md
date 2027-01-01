# RegulusPrivacyPlugin

!!! note "Status: runs inside ADK"
    The plugin runs in `beforeModelCallback`, where it rewrites every text part and every tool
    result (`functionResponse`) of the request, and in `afterModelCallback`, where it redacts the
    reply. Tokens such as `<NINO_1>` are numbered consistently within a request, and only counts
    per pattern reach the audit trail. Built-in patterns come from one shared catalogue in
    `regulus-ai-privacy` (`group.esploro.regulus.privacy.patterns.PiiCatalogue`), used by this
    plugin, the Spring `PiiPatternFilter` and the LangChain4j guardrails
    ([#47](https://github.com/esploro-group/regulus/issues/47)). See [Project status](../status.md).

## In one sentence

Detects PII patterns in prompts, tool results and model output, replaces them
with stable tokens, and never lets the raw values land in the audit trail.

## Who does it apply to?

Any agent that might receive personal data — which is essentially every
customer-facing agent. The plugin runs even when no profile is active, so
it doubles as good engineering hygiene.

## The two-minute explainer

The plugin hooks two callbacks:

- **`BeforeModelCallback` (mutating)** runs first. It scans the prompt body
  for matches against the configured patterns, replaces each with a stable
  token like `<NINO_1>`, and stores the mapping in the per-invocation
  context. The mutated prompt is what reaches the LLM; the raw value never
  leaves the JVM.
- **Tool results** going back to the model are redacted in the same pass.
  When a tool returns a customer record, an IBAN or an email address, ADK
  sends that result to the model in the next request as a `functionResponse`
  part. The plugin redacts every string value in it, nested maps and lists
  included, with the same token numbering as the text, so `<NINO_1>` means
  the same value wherever it appears in the request. The counts are recorded
  on the same `decision.model` audit event.
- **`AfterModelCallback`** runs on the response. It applies the same
  pattern set to the model's output before any downstream sink sees it —
  catching the case where the model happens to emit a number that looks
  like a NINO even though we didn't put one in.

Built-in patterns: NINO, IBAN, BIC, UK sort code, UK bank account number,
payment card number, UK postcode, email, NHS Number. All except NHS Number are
on by default. Add custom patterns via the builder.

### What is and is not redacted

Redacted, in what is sent to the model and in what it sends back:

- the text parts of the request (the prompt, the conversation so far);
- tool results (`functionResponse` parts): every string value, in nested maps
  and lists too ([#94](https://github.com/esploro-group/regulus/issues/94));
- the text parts of the model's reply.

Not redacted:

- function-call arguments. The tool needs the real values, so the arguments
  the model sends to a tool are left as they are.
- the tool's own result as stored in the session, and the user's message as
  stored in the session. Only the copy sent to the model is changed.
- values in a tool result that are not strings (numbers, booleans). A number
  such as an account number returned as an integer is not matched; return it
  as a string if it should be redacted.
- images, audio and other non-text parts.

The Python adapter (`regulus-adk`) sends the string values of tool results to
the control plane with the text parts and writes the redacted values back, so
Python agents get the same behaviour.

### What each built-in pattern matches

The table below states, for each built-in pattern, the identifier shape it is
meant to catch, the standard the format comes from, and the known misses.
Patterns are regular expressions, not validating parsers: they recognise a
shape, not necessarily a *valid* identifier. Where a check digit or a
country-specific rule is not enforced, that is called out explicitly so an
auditor knows what "redacted" does and does not mean.

| Pattern | Format it matches | Source standard | Known misses / false positives |
|---|---|---|---|
| `NINO` | UK National Insurance number: two letters, six digits, one letter A–D, compact (e.g. `AB123456C`) or consistently spaced (e.g. `AB 12 34 56 C`); case-insensitive ([#47](https://github.com/esploro-group/regulus/issues/47)) | HMRC National Insurance Manual **NIM39110** | Excludes prefixes HMRC never issues (`BG`, `GB`, `KN`, `NK`, `NT`, `TN`, `ZZ`) and letters D/F/I/Q/U/V; `O` is rejected as the second letter ([#28](https://github.com/esploro-group/regulus/issues/28)). Inconsistent spacing such as `AB 12 3456 C` is not matched. |
| `IBAN` | International Bank Account Number: country code + 2 check digits + up to 30 alphanumerics, compact or space-separated groups of four (e.g. `GB82 WEST 1234 5698 7654 32`); case-insensitive | **ISO 13616-1** | Checks the country-specific length and MOD 97-10 checksum before redaction ([#53](https://github.com/esploro-group/regulus/issues/53)). This does not verify that the account exists. |
| `BIC` | Bank Identifier Code / SWIFT code: 4 letters + 2 letters + 2 alphanumerics, optional 3-letter branch, e.g. `DEUTDEFFXXX` | **ISO 9362** | Characters 5–6 must be an ISO 3166-1 alpha-2 country code (plus `XK`), so ordinary words such as `PASSWORD` (WO) and `TRANSFER` (SF) are no longer matched ([#110](https://github.com/esploro-group/regulus/issues/110)). This only *reduces* false positives: a word like `CUSTOMER` (OM, Oman) or `TERMINAL` (IN, India) still matches; there is no BIC directory lookup. |
| `SORT_CODE` | UK sort code as `12-34-56` or `12 34 56`, with a consistent `-` or single-space separator; shared with the Spring filter ([#47](https://github.com/esploro-group/regulus/issues/47)) | UK sort code (Bankers' Clearing House convention) | Mixed separators (e.g. `12-34 56`) are not matched. The bare `123456` form is deliberately **not** matched because a bare six-digit run collides with dates such as `171226` ([#102](https://github.com/esploro-group/regulus/issues/102)). |
| `UK_ACCOUNT_NUMBER` | Eight-digit UK bank account number | UK bank account number convention | Compact calendar dates in `yyyyMMdd` form with a year 1900–2099 (e.g. `20261214`) are rejected, since they are commonly dates rather than account numbers ([#111](https://github.com/esploro-group/regulus/issues/111)). A non-date like `20260230` still matches. Trade-off: an account number that happens to be a valid date in that range is now missed; no bank-account validation is possible without the bank's modulus tables. |
| `CARD_NUMBER` | Payment card number, 13 to 19 digits: compact, grouped 4-4-4-4 or 4-6-5 (American Express), or as single digits such as `4 1 1 1 1 1 1 1 1 1 1 1 1 1 1 1`, with the same space or hyphen throughout ([#42](https://github.com/esploro-group/regulus/issues/42), [#443](https://github.com/esploro-group/regulus/issues/443)) | ISO/IEC 7812-1 | The **Luhn check digit is verified** ([#52](https://github.com/esploro-group/regulus/issues/52)). About one in ten other numbers of the same length passes by chance and is redacted, and so are IMEIs, which use the same check. Single digits match only as a whole run that does not start with `0`: phone numbers dialled with `00` are left alone, but a card number directly before or after other single digits, such as an expiry date read out the same way, is missed. Mixed or doubled separators, commas between digits and numbers spoken as words are not matched. |
| `UK_POSTCODE` | Royal Mail postcode, e.g. `SW1A 1AA`, with or without a space; case-insensitive | Royal Mail postcode format | Shape match only — no postcode-directory lookup, so a lookalike with a valid shape can match. Lower- and mixed-case input (e.g. `sw1a 1aa`) is now matched ([#101](https://github.com/esploro-group/regulus/issues/101)). |
| `EMAIL` | Common email address shape, e.g. `test@example.com` | RFC 5322 (address shape, simplified) | Deliberately permissive shape match; unusual but valid addresses may be missed and lookalike strings may match. |
| `NHS_NUMBER` | NHS Number, e.g. `9434765919`, with optional single spaces | NHS Data Dictionary | The **modulus-11 check digit is verified** ([#103](https://github.com/esploro-group/regulus/issues/103)): `9434765919` matches but `9434765918` does not. Other check digits (e.g. a valid-looking 10-digit date or reference) can still match if they happen to satisfy modulus-11. |

### Shared catalogue

`PiiCatalogue` in `regulus-ai-privacy` is the only place built-in PII regexes are
defined. Each entry carries its identifier name, field type, pattern, optional
check-digit / shape validator, filter mask text and source citation. The ADK
plugin, the Spring `PiiPatternFilter` and the LangChain4j guardrails all read
from it, so the strict HMRC NINO rules, consistent sort-code separators,
case-insensitive postcode/NINO matching, `Iban.CANDIDATE` + MOD 97-10,
modulus-11 NHS Number and Luhn card checks apply identically across components
([#47](https://github.com/esploro-group/regulus/issues/47)). Components differ
only in which identifiers they enable: the ADK plugin and the LangChain4j
guardrails include NHS Number, while the Spring filter's default set does not.

## What it actually requires of an engineer

- Pick the patterns you need at agent build time (`withPatterns(...)`).
- Add custom patterns if your data has sector-specific shapes
  (e.g. customer IDs in a known format).
- Decide what to do with the redaction map in your application — usually:
  nothing. The map exists for *forensic reconstruction* by an authorised
  operator with access to the audit context.

## What Regulus does for you

- Stable token IDs (`NINO_1`, `NINO_2` if multiple) so a model can refer to
  the entity without seeing it.
- Output re-redaction so streamed responses are scrubbed before any other
  plugin sees them.
- Audit-friendly metadata: every event includes a `redactions: [...]` array
  listing what was removed.

## Saves you ~

- ~3 engineer-weeks for the pattern set, tests, and audit hook. Plus
  ongoing pattern maintenance as banking formats and regional IDs change.

## Code: minimal

```java
RegulusPrivacyPlugin privacy = RegulusPrivacyPlugin
    .withPatterns(
        RegulusPrivacyPlugin.BuiltInPattern.NINO,
        RegulusPrivacyPlugin.BuiltInPattern.IBAN,
        RegulusPrivacyPlugin.BuiltInPattern.EMAIL
    ).build();
```

## Code: production

```java
RegulusPrivacyPlugin privacy = RegulusPrivacyPlugin
    .withPatterns(
        RegulusPrivacyPlugin.BuiltInPattern.NINO,
        RegulusPrivacyPlugin.BuiltInPattern.IBAN,
        RegulusPrivacyPlugin.BuiltInPattern.BIC,
        RegulusPrivacyPlugin.BuiltInPattern.SORT_CODE,
        RegulusPrivacyPlugin.BuiltInPattern.UK_ACCOUNT_NUMBER,
        RegulusPrivacyPlugin.BuiltInPattern.CARD_NUMBER,
        RegulusPrivacyPlugin.BuiltInPattern.UK_POSTCODE,
        RegulusPrivacyPlugin.BuiltInPattern.EMAIL,
        RegulusPrivacyPlugin.BuiltInPattern.NHS_NUMBER)
    .pattern("CUSTOMER_ID", Pattern.compile("\\bCUST-\\d{8}\\b"))
    .build();
```

The Spring starter wires the standard set automatically; add custom
patterns via a `@Bean` that produces a `RegulusPrivacyPlugin` and rely on
`@ConditionalOnMissingBean` to win.

### Leaving out a default pattern

Card numbers are redacted by default. To leave them out, or any other default
pattern, list the patterns you want and pass the plugin to
`RegulusPlugins.builder(profile).privacy(...)`, or return it from a `@Bean` with
the Spring starter:

```java
RegulusPrivacyPlugin withoutCardNumbers = RegulusPrivacyPlugin
    .withPatterns(
        RegulusPrivacyPlugin.BuiltInPattern.NINO,
        RegulusPrivacyPlugin.BuiltInPattern.IBAN,
        RegulusPrivacyPlugin.BuiltInPattern.BIC,
        RegulusPrivacyPlugin.BuiltInPattern.SORT_CODE,
        RegulusPrivacyPlugin.BuiltInPattern.UK_ACCOUNT_NUMBER,
        RegulusPrivacyPlugin.BuiltInPattern.UK_POSTCODE,
        RegulusPrivacyPlugin.BuiltInPattern.EMAIL
    ).build();
```

`regulus-server` always uses the default patterns.

## How to verify

- Run `./gradlew :platform:core:regulus-ai-adk-plugins:test --tests '*PrivacyDocumentationTest'`
  to check that the table lists exactly the built-in pattern enum names. A missing or stale row
  fails the test with the differing names; the test does not validate each row's description.
- Send a prompt containing `AB123456C` → audit shows
  `redactions: [NINO_1]`; the LLM gets the redacted form.
- Add a synthetic NINO in the *response* (mock the model) → audit shows
  the response redaction also fired.
- Have a tool return `{"nino": "AB123456C"}` → the model's next request
  contains `<NINO_1>`, not the raw value, and the `decision.model` audit
  event lists `NINO: 1`
  (`RegulusControlsInRunnerTest.Privacy.piiInAToolResultIsRedactedBeforeItGoesBackToTheModel`).

## What an auditor will ask

1. **"What PII types does this agent see?"** Built-in pattern list + any
   custom additions.
2. **"How do you know it works?"** Test fixtures in
   `BuiltInPatternsTest`.
3. **"What if a new PII type appears?"** Custom-pattern path; release
   cadence.

## What this doesn't cover

- **Detection of PII in non-text fields** (images, audio). Out of scope.
- **De-identification beyond redaction** (e.g. k-anonymity for analytics).
  Different problem.
- **Tracking which model has been exposed to which token historically.**
  Per-invocation only.

## Citations

- See [GDPR](../compliance/eu/gdpr.md), [UK GDPR](../compliance/uk/uk-gdpr.md),
  [NHS DSPT](../compliance/uk/nhs-dspt.md) for the regulatory context.
