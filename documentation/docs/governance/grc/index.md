# GRC integration

How Regulus' evidence stream lands in your GRC tool.

## The model

`RegulusGovernanceEvidencePlugin` runs downstream of `RegulusAuditPlugin`.
For every audit event whose `mechanism` is bound to a control by the
active `GovernanceFramework`, the plugin builds a
`GrcEvidenceEnvelope` and dispatches it to every configured
`GrcEvidenceAdapter`.

```
audit event
   │
   ▼
RegulusAuditPlugin            → audit topic (always)
   │
   ▼
RegulusGovernanceEvidencePlugin
   │
   ├──► ServiceNowIrmAdapter      → sn_grc_control_evidence
   ├──► OneTrustAiGovernanceAdapter → /api/aigov/v1/evidence
   ├──► MetricStreamAdapter       → /api/v1/intake/<app>/evidence
   ├──► WebhookAdapter (HMAC)     → arbitrary endpoint
   └──► KafkaAdapter              → topic for any subscriber
```

Adapters are **opt-in**: no adapter is wired by default. Each is
enabled and configured per-tenant in YAML.

## Pages

- [ServiceNow IRM](servicenow-irm.md)
- [OneTrust AI Governance](onetrust.md)
- [MetricStream](metricstream.md)
- [Generic webhook](webhook.md)

## Why pluggable

Two reasons:

1. **Vendor diversity.** ServiceNow / OneTrust / MetricStream / LogicGate /
   Riskonnect / RSA Archer / IBM OpenPages all have valid customer bases.
   A single canonical format would lose half of them.
2. **Tenant schema variance.** Even within one vendor, customers have
   custom fields, custom apps, custom workflows. Every adapter exposes a
   `fieldMappings` override so a deploying team can bind to their tenant
   without forking Regulus.

See [ADR-011](https://github.com/esploro-group/regulus/blob/main/docs/decisions/ADR-011-grc-integration-via-pluggable-adapters.md)
for the rationale.

## Reliable delivery: outbox, retry, dead-letter

By default an adapter makes one attempt, and `RegulusGovernanceEvidencePlugin` records a
`grc-adapter-failure` audit event if it fails. When an outage outlasts one request, set
`regulus.grc.outbox-dir`:

```yaml
regulus:
  grc:
    outbox-dir: /var/lib/regulus/grc-outbox
    outbox-drain-interval: 5s
```

Each adapter is then wrapped in a `ReliableEvidenceDelivery`:

1. **Outbox before delivery.** The envelope is written to
   `<outbox-dir>/<vendor-id>/pending/<id>.json` (temp file + atomic move) before the first
   attempt, and removed only after the receiver answers 2xx.
2. **Typed failures.** The HTTP adapters throw `GrcDeliveryException` carrying the HTTP
   status and `Retry-After`. Transport errors, 429 and 5xx are retryable; other 4xx are
   permanent.
3. **Retry with backoff.** A retryable failure is rescheduled for
   `max(exponential backoff, Retry-After)` — 1s, 2s, 4s, … capped at 5 minutes, 5 attempts
   by default. `emit` returns normally, so the agent invocation is not blocked.
4. **Dead-letter is an audit event.** A permanent failure, or a retryable one that reaches
   the cap, moves the entry to `<outbox-dir>/<vendor-id>/dead-letter/` and raises a
   `grc-evidence-dead-lettered` audit event on the `AuditSink` with the vendor, evidence
   event id, control, attempt count and reason.

Delivery is at-least-once: a crash between the receiver processing a request and the
outbox entry being removed re-delivers that event once. Every HTTP adapter sends the
envelope's `eventId` as an `Idempotency-Key` header, so a receiver that supports one
collapses the duplicate automatically. The vendor pages remain experimental, so whether a
given tenant honours the header is unverified: a vendor that does not implement idempotency
keys ignores it, and receivers should still de-duplicate on `eventId` in the body.

Without `outbox-dir` the adapters behave as before: one attempt, and the plugin audits
the failure. The outbox is a file queue for deployments without a database; a database
outbox in `regulus-ai-persistence` is not part of this change.

## Fail-loud at startup

`AdapterHealthCheck` runs before the ADK `App` activates. If any
configured adapter can't reach its target — bad URL, bad credentials,
firewall rule — the application refuses to start. Same shape as
[residency by construction](https://github.com/esploro-group/regulus/blob/main/docs/decisions/ADR-008-residency-by-construction.md).

## What an adapter does *not* do

- **Define the controls.** The GRC tool's control library does that.
  Adapters reference controls by id.
- **Determine whether a control "passed."** Regulus emits the audit
  fact (`result=pass`, `result=fail`, etc.). The GRC tool's testing
  workflow decides what to do with it.
- **Push policies into the agent.** Policy flow is the other direction.
  Regulus enforces policy in code; the GRC tool stores the canonical
  text.

## Authentication

| Adapter | Auth |
|---|---|
| ServiceNow IRM | Basic auth or OAuth2 bearer token |
| OneTrust AI Governance | API key (`X-OneTrust-API-Key`) |
| MetricStream | Bearer token |
| Webhook | HMAC-SHA256 signature in `X-Regulus-Signature` header |

Credentials are supplied via Spring properties (`regulus.grc.<vendor>.*`)
and should come from a secrets store (Vault, GSM, Secret Manager) — not
the YAML file itself. Resist the temptation.
