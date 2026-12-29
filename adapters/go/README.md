# regulusadk-go: Regulus for ADK Go

`regulusadk-go` puts the Regulus controls into a [Google ADK for Go](https://github.com/google/adk-go)
agent (`google.golang.org/adk/v2` v2.10.0, Go 1.26.12 or later as required by ADK Go).
It is one `plugin.Plugin`, `regulusadk.NewPlugin`, that calls the Regulus control
plane from ADK's lifecycle callbacks.

The decisions are not re-implemented in Go. They come from `regulus-server`, which runs the
same Java plugins a Java `Runner` uses. Go agents therefore get the same policy and redaction
decisions, the same kill switch and the same hash-chained audit trail as Java and Python agents.
See [ADR-013](../../docs/decisions/ADR-013-multi-language-adk-via-local-control-plane.md) for why.

> Status: alpha, not yet published as a tagged module. Use it from this repository.

## What it does

| ADK callback | Regulus controls (run by the server, in this order) |
|---|---|
| `BeforeRunCallback` | kill switch. A refusal (`halt`) ends the invocation. |
| `BeforeAgentCallback` | records `agent.start`, then kill switch and data residency |
| `BeforeModelCallback` | kill switch, identity expiry, policy, model risk, then PII redaction of every text part of the request and of every string in the tool results going back to the model (function-call arguments are left alone) |
| `AfterModelCallback` | records `model.call`, then redacts PII in the reply; skips both for a Regulus refusal |
| `BeforeToolCallback` | kill switch, identity expiry and policy (receives tool arguments sent to `/v1/check`, never written to the audit trail). A required confirmation uses ADK tool confirmation; the tool runs once a human confirms. |
| `AfterToolCallback` | records `tool.call` with argument names only; skips for a Regulus refusal |
| `OnModelErrorCallback`, `OnToolErrorCallback`, `OnAgentErrorCallback` | record `model.error`, `tool.error` and `run.error` |

A refused model call becomes a model reply that says which control refused it and why, citing the
clause. A refused tool call becomes a tool result of the form
`{"error": "...", "regulus": {"decision", "control", "code", "reason", "clause"}}`, the same
shape as the Java plugins. A `halt` also ends the invocation.

**It fails closed.** If the server cannot be reached, answers with an error, or sends something it
cannot read, every check is a block with code `control_plane_unreachable`. If an audit event
cannot be written, the callback returns `regulusadk.UnavailableError` and the run stops.

## Registration order and limits

Register `regulusadk.NewPlugin(client)` **before any other plugin or callback**. The controls run
in ADK callback order, so a callback registered before it can change tool arguments or model
requests after the Regulus check and before the call executes.

Two ADK Go execution modes are not covered:

- **`RunLive`** does not invoke the model callbacks, so `BeforeModelCallback` and
  `AfterModelCallback` do not run and the model would be called ungoverned. Do not use `RunLive`
  with this plugin.
- **SSE streaming** calls `AfterModelCallback` once per partial chunk (`resp.Partial`). A refusal
  on a partial chunk still blocks, but redaction is applied to each chunk as it arrives rather
  than to the complete answer. Prefer a non-streaming `Run` where possible.

The `"regulus"` marker in a tool result (`{"regulus": {...}}`) identifies a Regulus refusal so
that `AfterToolCallback` does not record it as a tool call. A tool can return a value with the
same key and skip the `tool.call` audit event; the marker is a convenience, not a security
boundary. Controls are still enforced by `/v1/check`; tracking refusals by function-call ID would
make this exact.

## Quickstart (offline, no API keys)

From the repository root:

```bash
# 1. Build and start the control plane (Java 21).
./gradlew :platform:server:regulus-server:shadowJar
export REGULUS_SERVER_TOKEN=dev-token
java -jar platform/server/regulus-server/build/libs/regulus-server-*.jar serve \
    --profiles eu-ai-act,uk-gdpr,fca-sysc --deployment-region europe-west2 \
    --audit-file build/regulus-go-audit.jsonl &

# 2. Run the example agent (stub model, no keys).
cd adapters/go && go run ./examples/quickstart

# 3. Check the audit chain the server wrote (from the repository root).
./gradlew :platform:cli:regulus-cli:shadowJar
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-*.jar audit verify build/regulus-go-audit.jsonl
```

The example runs five turns: PII is redacted before the model sees it, a missing purpose code
is blocked under UK GDPR, a region outside the allowlist is refused, an active kill switch stops
the run (and lifting it needs a second operator), and a normal turn goes through. It exits
non-zero if any control does not behave as expected.

If port 8787 is taken, pass `--port` to the server and set `REGULUS_SERVER_URL` to match.

## Use it in your agent

```go
client, err := regulusadk.NewClient()
if err != nil { return err }
p, err := regulusadk.NewPlugin(client) // register it first
if err != nil { return err }

sessions := session.InMemoryService()
r, err := runner.New(runner.Config{
    AppName: "bank",
    Agent:   agent,
    SessionService: sessions,
    PluginConfig: runner.PluginConfig{Plugins: []*plugin.Plugin{p}},
})

sess, err := sessions.Create(ctx, &session.CreateRequest{
    AppName: "bank",
    UserID:  "u1",
    State: map[string]any{
        regulusadk.PurposeCode: "account-servicing",
        regulusadk.Region:      "europe-west2",
        regulusadk.TenantID:    "acme",
        regulusadk.AttributePrefix + "vulnerable_customer": "false",
    },
})
```

`regulusadk.NewClient()` reads these settings (explicit options override them):

| Environment variable | Default | Purpose |
|---|---|---|
| `REGULUS_SERVER_URL` | `http://127.0.0.1:8787` | Base URL of the Regulus server. Must be `http://` or `https://` with a valid port. |
| `REGULUS_SERVER_TOKEN` | Unset | Bearer token for the server. If unset, the `Authorization` header is omitted. |
| `REGULUS_SERVER_TIMEOUT` | `5.0` | Timeout per request in seconds; must be positive and finite, or `NewClient` returns an error. |

Pass `regulusadk.WithBaseURL`, `WithToken`, `WithTimeout` or `WithHTTPClient` to `NewClient` to
configure it in code. `Client.Check` never returns an error: every failure becomes a fail-closed
block decision. `Client.Record` returns `*regulusadk.UnavailableError` on failure.

The session-state keys are the same as the Java `RegulusState` keys and the Python adapter:

| Key | Meaning |
|---|---|
| `regulus.purpose_code` | Purpose of processing; required by profiles with purpose binding (UK GDPR) |
| `regulus.subject_id` | The data subject the call is about |
| `regulus.tenant_id` | Tenant; also the kill-switch scope `tenant:<id>` |
| `regulus.region` | Where the call is processed, checked against the residency allowlist |
| `regulus.identity.expires_at` | Token expiry as an ISO instant with seconds and an offset, e.g. `2030-01-01T05:30:00+05:30` or `2030-01-01T00:00:00Z`, sent in UTC. An unparseable value counts as expired (`1970-01-01T00:00:00Z`). |
| `regulus.attr.<name>` | Policy attributes, e.g. `regulus.attr.vulnerable_customer` |

## Use the client without ADK

`regulusadk` can be used without an ADK runner:

```go
c, err := regulusadk.NewClient()
if err != nil { return err }
d := c.Check(ctx, "run", map[string]any{
    "app_name": "bank", "agent_name": "assistant", "tenant_id": "acme",
    "user_id": "u1", "session_id": "s1", "invocation_id": "inv-1",
    "purpose_code": "account-servicing", "region": "europe-west2",
}, regulusadk.CheckOptions{Target: "bank"})
if !d.Allowed() {
    return errors.New(d.RefusalMessage())
}
```

## Operating the kill switch

```go
c, _ := regulusadk.NewClient()
_, _ = c.ActivateKillSwitch(ctx, "tenant:acme", "ops-alice", "suspected prompt injection")
_, _ = c.RequestKillSwitchDeactivation(ctx, "tenant:acme", "ops-alice", "resolved")
_, _ = c.ConfirmKillSwitchDeactivation(ctx, "tenant:acme", "ops-bob") // a different operator
```

Scopes are `global`, `app:<app_name>`, `tenant:<tenant_id>` and `agent:<agent_name>`. The server
refuses kill-switch changes unless it was started with a token.

## Tests

```bash
cd adapters/go
go build ./... && go vet ./... && go test ./...
```

Unit tests run the plugin inside a real ADK Go `runner.Runner` against an `httptest.Server`
fake of the API, and share the Python adapter's CSV fixtures for scalar, float and identity
expiry parity. `TestAgainstRealServer` runs against a live `regulus-server` when
`REGULUS_SERVER_URL` is set (CI does this on every push).

## The API

The control plane is described by an OpenAPI 3.1 document, served at `/v1/openapi.yaml` and kept
in [`platform/server/regulus-server/src/main/resources/openapi.yaml`](../../platform/server/regulus-server/src/main/resources/openapi.yaml).
Adapters for other languages follow this package; see the language matrix in the main
[README](../../README.md#language-support).
