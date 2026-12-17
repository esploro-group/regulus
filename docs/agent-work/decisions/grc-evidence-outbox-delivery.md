# GRC evidence outbox delivery layer

**Date**: 2026-12-17
**Issue**: #33
**Session**: [2026-12-17-2215-opencode](../sessions/2026-12-17-2215-opencode.md)

## Context

The GRC adapters made a single `HttpClient` call and the governance plugin turned any failure
into a `grc-adapter-failure` audit event. A vendor outage therefore meant missing evidence with
no record of what was missed.

## Decisions

### 1. File outbox in `regulus-ai-grc-adapters`, not a table in `regulus-ai-persistence`

The persistence module's tests are excluded in CI and it needs Postgres, so an outbox table
could not be verified here. A file-backed outbox (`pending/` + `dead-letter/`, atomic rename)
works for any deployment, has no schema or migration to coordinate, and keeps the adapters
module free of Spring. A database outbox can be added later behind the same `EvidenceOutbox`
interface.

### 2. At-least-once delivery, de-duplicate on `eventId`

An entry leaves the outbox only after a 2xx, so a crash between the receiver processing the
request and the outbox removal re-delivers the event once. The envelope's `eventId` is already
the audit `event_id`, which is stable, so receivers can de-duplicate on it. The vendors'
support for an idempotency key is not documented anywhere we could verify; a header can be
added once confirmed.

### 3. Typed failures out of the adapters

`GrcDeliveryException` carries the status, the parsed `Retry-After` and a `Verdict`
(`RETRYABLE` for transport errors, 429 and 5xx; `PERMANENT` for other 4xx). A permanent
failure is dead-lettered immediately — retrying an invalid API key for an hour only delays the
inevitable. The shared `VendorHttp` exchange holds the only try/catch and logging in the
adapter path.

### 4. Dead-letter is an audit event

`GrcDeadLetterAudit` turns a dead-lettered entry into a `grc-evidence-dead-lettered` audit
event on the plugin's `AuditSink` (vendor, evidence event id, control, attempts, reason). The
dead-letter file remains inspectable under `<outbox-dir>/<vendor-id>/dead-letter/`.

### 5. Opt-in in the Spring Boot starter

Reliable delivery is enabled only when `regulus.grc.outbox-dir` is set, so existing
deployments keep the single-attempt behaviour and the existing starter tests are unaffected.

### 6. Vendor adapters marked experimental

The endpoints and payloads have not been verified against live ServiceNow, OneTrust or
MetricStream tenants. The adapter Javadoc and the four GRC pages say so explicitly, per the
issue's "cite or mark experimental" criterion. The WireMock contract tests pin our request
shape, not the vendor's real API.

## Consequences

- Evidence survives receiver outages and process restarts; gaps become audit events.
- The outbox directory is local disk state: in a multi-replica deployment each replica has its
  own queue, so a database-backed outbox is the follow-up for shared storage.
- `regulus-ai-grc-adapters` gained `slf4j-api` and Lombok (compile-only), and WireMock as a
  test dependency.
