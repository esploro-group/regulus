# adk-quickstart: Regulus on Google ADK, offline

A Spring Boot console app with one ADK agent. The Regulus ADK starter builds the ADK `Runner`
and registers the Regulus plugins on it; the app runs five turns that each show a control
taking effect, then checks the audit chain.

It runs offline. The model is `StubModel`, a scripted stand-in for Gemini, so you need no API key,
no GCP project and no network once the build has its dependencies.

## Prerequisites

- JDK 21 (or Docker; see [AGENTS.md](../../AGENTS.md))

## Run it

```bash
./gradlew :examples:adk-quickstart:bootRun
```

Output (abridged):

```text
Regulus plugins on the ADK Runner, in order: regulus-audit -> regulus-kill-switch -> regulus-identity-expiry -> regulus-data-residency -> regulus-policy -> regulus-model-risk -> regulus-privacy

1. PII is redacted before the model sees it
   user:  My NINO is AB123456C and my email is jane@example.com. What is my balance?
   model saw: My NINO is <NINO_1> and my email is <EMAIL_1>. What is my balance?
   agent: Your balance is 1200 GBP.

2. A call with no purpose code is blocked (UK GDPR Art. 5(1)(b))
   user:  What is my balance?
   agent: Regulus blocked this call (regulus-policy: missing_purpose). Purpose code is required under EU AI Act + UK GDPR + DPA 2018 + FCA SYSC + Consumer Duty [UK GDPR Art. 5(1)(b)]

3. A call routed outside europe-west2 is refused
   agent: Regulus blocked this call (regulus-data-residency: residency_violation). Region us-central1 is outside the allowlist [europe-west2]. [GDPR Arts. 44-49]

4. The kill switch stops the agent
   agent: Regulus stopped this run (regulus-kill-switch: kill_switch_active). The kill switch for scope 'agent:assistant' is active. [EU AI Act Art. 14(4)(e)]

5. Two operators switch it back off, and the agent runs again
   agent: You said: Hello

Audit chain: 13 events in build/regulus-audit.jsonl, hash chain verified
```

Verify the chain with the CLI too:

```bash
./gradlew :platform:cli:regulus-cli:shadowJar
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar \
    audit verify examples/adk-quickstart/build/regulus-audit.jsonl
# regulus audit verify: OK (13 events)
```

`QuickstartDemoTest` runs the same app in CI and checks each line above.

## How it is put together

- `RegulusAdkQuickstartApplication` defines the agent (`LlmAgent` with `StubModel` and one tool,
  `getBalance`). That is the only ADK code the app writes.
- The starter (`regulus-ai-adk-spring-boot-starter`) reads `application.yaml`, builds the
  plugins and creates a `Runner` for the agent with them registered. If you build your own
  `Runner`, inject the `RegulusPlugins` bean and pass `regulusPlugins.asList()` to it.
- Each turn passes its per-call inputs in ADK session state: `regulus.purpose_code`,
  `regulus.region`, and so on (see `RegulusState`).
- `application.yaml` composes EU AI Act + UK GDPR + FCA SYSC, pins residency to `europe-west2`
  (the session service location must be inside it, or the app does not start), sets a
  `STANDARD` model-risk ceiling, and writes the audit chain to `build/regulus-audit.jsonl`.

## Use a real model

Replace `StubModel` in `rootAgent(...)` with a model name, for example
`.model("gemini-2.5-flash")`, and set `GOOGLE_API_KEY` (or Vertex AI credentials) as described in
[Google's ADK Java quickstart](https://google.github.io/adk-docs/get-started/java/). Regulus does
not change.

## Where to read next

- [Plugin reference](../../documentation/docs/plugins/index.md): one page per control.
- [Project status](../../documentation/docs/status.md)
- [Python agents](../../adapters/python/README.md): the same controls for ADK Python, through
  `regulus-server`.
