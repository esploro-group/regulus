# ADR-013: Other ADK languages through a local control plane

- Status: Accepted
- Date: 2026-12-16
- Related: ADR-001 (dual-control kill switch), ADR-006 (ADK as the primary runtime)

## Context

Google ADK now ships in four languages, each with its own plugin API:

| Language | Package (checked 2026-12-16) | Plugin surface |
|---|---|---|
| Java | `com.google.adk:google-adk` 2.0.0 | `BasePlugin`, callbacks return `Maybe`/`Completable` |
| Python | `google-adk` 2.16.1 | `BasePlugin(name)`, async keyword-only callbacks; `App(plugins=[...])` |
| TypeScript | `@google/adk` 2.6.0 | `BasePlugin`, async callbacks taking one object; `new InMemoryRunner({plugins})` |
| Go | `google.golang.org/adk/v2` v2.10.0 | `plugin.New(plugin.Config{...})` with function fields; `runner.Config{PluginConfig}` |

The callbacks line up closely across the four: before/after run, agent, model and tool, plus
error callbacks, with "return a value to short-circuit" semantics. What differs is the
language, not the model.

Regulus' value is in the decisions and the evidence: the compliance profiles and their policy
guards, the PII patterns, the dual-control kill switch, model tiering, residency, and one
hash-chained audit trail that `regulus audit verify` can check. Those live in the Java core.

## Decision

Keep the Java core as the single source of truth. Expose it as a small local HTTP API,
`regulus-server serve` (module `platform/server/regulus-server`, OpenAPI 3.1 in
`src/main/resources/openapi.yaml`), and give each other language a thin ADK plugin that calls
it.

- `POST /v1/check` runs the controls for one phase (`run`, `agent`, `model`, `tool`,
  `model_output`) through the same `RegulusPlugins` instances and order a Java `Runner` uses,
  records the decision on the audit chain, and returns it with any redacted text.
- `POST /v1/audit/events` appends what the agent did (agent start, model and tool calls,
  errors) to the same chain.
- `/v1/kill-switch/{scope}` reads and changes the kill switch, with dual-control
  deactivation. Changes need a token.
- The server binds to loopback by default and is meant to run beside the agent (local process
  or sidecar), not as a shared network service.

Adapters must fail closed: an unreachable server, an error status or an unreadable answer is a
block (`control_plane_unreachable`), and a failed audit write stops the run.

The Python adapter (`adapters/python`, package `regulus-adk`) is the reference. Go and
TypeScript adapters follow the same API and the same session-state keys (`regulus.*`).

## Consequences

- One implementation of every rule. A fix to a profile, a PII pattern or the chain format
  applies to every language at once, and a Python agent's events verify with the same CLI.
- Adapters are small (the Python plugin is under 300 lines) and easy for contributors to write
  and review.
- Every governed step costs a local HTTP round trip (sub-millisecond to a few ms on loopback);
  model calls take hundreds of milliseconds, so this is not the bottleneck.
- Operators run a JVM process beside non-Java agents. The server is a single fat jar; a
  container image can follow later.
- The server is a new availability dependency. Failing closed makes an outage visible (calls
  are refused) rather than silent (calls go ungoverned).
- Kill-switch state is in memory in the server, as it is in the Java plugin's default store.
  Several agent processes that share one server share one switch; a persistent store is a
  follow-up.

## Alternatives considered

- **Native port per language.** Re-implement profiles, policy guards, redaction patterns, the
  kill switch and the hash chain in Python, Go and TypeScript. Lowest latency and no extra
  process, but four implementations of compliance logic would drift, every regex and clause
  would need parity tests in four languages, and the audit chains would need byte-identical
  canonicalisation across them. For a project whose claim is "these exact controls ran",
  drift is the failure that matters most. Rejected.
- **Embed the JVM (JNI, GraalVM native libraries).** Avoids a network hop but ties each
  adapter to platform-specific native builds and makes installation much harder. Rejected.
- **gRPC instead of HTTP/JSON.** Typed stubs and streaming, but a heavier toolchain for
  contributors and no real gain for small request/response calls. HTTP/JSON with an OpenAPI
  document can be called from any language with its standard library. Could be added later
  behind the same control-plane interface.
- **Policy-as-data only (ship the profiles as JSON, evaluate natively).** Covers policy but not
  redaction, the kill switch or the audit chain, which are where most of the logic is.

## References

- `platform/server/regulus-server/src/main/resources/openapi.yaml`
- `adapters/python/README.md`
- `platform/core/regulus-ai-adk-plugins` (`RegulusControlPlane`, `RegulusPlugins.ORDER`)
