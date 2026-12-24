# Your first compliant agent

!!! warning "Status"
    Regulus is not on Maven Central or the Gradle Plugin Portal yet. Build from
    source and run `./gradlew publishToMavenLocal`, add `mavenLocal()` to your
    repositories, and use version `0.2.0-SNAPSHOT` instead of the version shown
    below. See [Install the CLI](install-cli.md) and [#6](https://github.com/esploro-group/regulus/issues/6).

You already have an ADK agent. This page shows how to drop Regulus in
without ripping anything out.

## Starting point

Assume a working ADK + Spring Boot agent like the one in the [ADK
quickstart](adk-quickstart.md) — or an existing app of your own.

## 1. Add the dependencies

```kotlin
implementation(platform("group.esploro:regulus-ai-bom:0.2.0-SNAPSHOT"))
implementation("group.esploro:regulus-ai-adk-spring-boot-starter")
```

## 2. Add the configuration

```yaml
regulus:
  compliance:
    profiles: [uk-gdpr, fca-sysc]    # pick the ones that apply to you
  adk:
    name: my-agent
    session-service:
      kind: in-memory
      location: europe-west2          # must be inside residency.allowed-regions
    audit:
      sink: jsonl                     # stdout or kafka too
      file: regulus-audit.jsonl
    residency:
      allowed-regions: [europe-west2]
    kill-switch:
      enabled: true
      dual-control: true
    model-risk:
      tenant-tier: REGULATED
```

Run the app. With a `BaseAgent` bean defined, the starter creates an ADK `Runner` with the
Regulus plugins registered, in the
[documented order](../plugins/index.md#order-and-how-a-block-is-reported).

## 3. Tell Regulus about each call

The plugins read the caller's context from ADK session state. Set it when you create the
session, or per turn with the `stateDelta` argument of `Runner.runAsync`. Typically the values
come from your authentication context or request headers:

```java
Map<String, Object> state = Map.of(
    RegulusState.PURPOSE_CODE, request.getHeader("X-Purpose-Code"),      // purpose binding
    RegulusState.SUBJECT_ID, customerId,                                  // the data subject
    RegulusState.TENANT_ID, tenantId,                                     // also a kill-switch scope
    RegulusState.REGION, "europe-west2",                                  // checked by residency
    RegulusState.IDENTITY_EXPIRES_AT, token.getExpiresAt().toString(),    // checked by the expiry guard
    RegulusState.ATTRIBUTE_PREFIX + "vulnerable_customer", vulnerable ? "true" : "false");
Session session = runner.sessionService()
    .createSession(runner.appName(), userId, state, null).blockingGet();
```

`Map.of` rejects nulls, so leave a key out rather than passing `null`; a blank value is
treated as absent. An expiry that cannot be parsed counts as
expired.

## 4. Watch the audit log

Each step of a run writes an event to the hash-chained audit trail: `agent.start`,
`model.call`, `tool.call`, and a `decision.<phase>` event for every block, confirmation or
redaction. A blocked model call, as written by the `jsonl` sink:

```json
{
  "event": {
    "type": "POLICY_VIOLATION",
    "timestamp": "2026-12-16T21:31:38.353733672Z",
    "correlationId": "e-5f1c...",
    "userId": "u1",
    "agentId": "assistant",
    "operation": "decision.model",
    "resource": "gemini-2.5-flash",
    "outcome": "BLOCKED",
    "message": "Purpose code is required under UK GDPR + DPA 2018 + FCA SYSC + Consumer Duty",
    "details": {
      "clause": "UK GDPR Art. 5(1)(b)",
      "code": "missing_purpose",
      "control": "regulus-policy",
      "decision": "block",
      "phase": "model",
      "profile": "uk-gdpr+fca-sysc"
    },
    "metadata": { "app": "my-agent", "region": "europe-west2", "session_id": "...", "tenant_id": "acme" }
  },
  "chainIndex": 1,
  "previousEventHash": "b059...",
  "eventHash": "99cc..."
}
```

Check a file with `regulus audit verify regulus-audit.jsonl`.
After a restart, new events continue the
same chain in the same file, so the whole history verifies as one chain. If the file's last line is cut
off or is not a sealed event, the agent refuses to start until the file is repaired or moved aside.


## 5. Test failure modes

- Leave out `regulus.purpose_code` → the model call is refused with `missing_purpose`
  (UK GDPR Art. 5(1)(b)).
- Set `regulus.attr.vulnerable_customer` to `true` under `fca-sysc` → a tool call asks for a
  human through ADK `ToolConfirmation` and runs once confirmed; a model call is refused.
- Set `regulus.region` to `us-central1` → the agent is refused with `residency_violation`.
- Set `regulus.identity.expires_at` to a time in the past → calls are refused by the
  identity-expiry guard.
- Set `model-risk.tenant-tier` to `STANDARD` and use a `REGULATED`-tier model (for example
  `gemini-2.5-pro`) → the model call is refused by model risk.

## What changed

The agent's behaviour didn't change: it still does its work. What changed is the envelope:
every step is checked against the profile, PII is redacted before the model sees it, and every
decision is on a verifiable audit trail.

## Next

- [Multi-agent with A2A](multi-agent-a2a.md): extend the envelope across agent hops.
- [Deploy to Vertex AI Agent Engine](vertex-deploy.md): production hardening.
- [Compliance pages](../compliance/index.md): pick more profiles.
