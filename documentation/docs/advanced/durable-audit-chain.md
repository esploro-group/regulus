# Durable audit chain

Regulus seals every audit event on a SHA-256 hash chain when audit integrity is enabled
(`regulus.ai.observability.audit.integrity.enabled=true`). This page explains where the
sealed chain is stored, how a writer resumes it after a restart, and how an auditor verifies
a stored chain without trusting the application. For the sealing algorithm and the
`SealedAuditEvent` wrapper see [Security architecture](security-architecture.md#audit-integrity).

## What gets sealed

Each `AuditEvent` is appended to an `AuditChain`, producing a `SealedAuditEvent` with:

| Field | Meaning |
|---|---|
| `chainId` | Writer chain id. Events with different chain ids are independent chains. |
| `chainIndex` | Zero-based position in that chain. |
| `previousEventHash` | `eventHash` of the predecessor, or 64 zeros for index 0. |
| `eventHash` | `SHA-256(previousEventHash \| canonicalJson(event))`. |
| `signature`, `keyId` | Detached signature and key id when a `KeyProvider` is configured. |

Every sink receives the sealed wrapper. A sink that wants the chain to be durable overrides
`AuditSink.writeSealed(SealedAuditEvent)`; the default `writeSealed` only forwards the bare
event, which drops the chain fields.

## Where the chain lives

### Postgres: `audit_events`

`DatabaseAuditSink` stores the chain columns that migration
`V003__audit_events_chain.sql` adds to `audit_events`:

- `tenant_id` (default `default`) and `jurisdiction` — provenance scope, set through the
  sink constructor `DatabaseAuditSink(dataSource, batchSize, flushIntervalMs, tenantId, jurisdiction)`
- `chain_id`, `chain_index`, `prev_hash`, `event_hash` — the chain position
- `signature`, `key_id` — signature artefacts
- `event_json` — the canonical JSON of the event that was hashed; the verifier recomputes
  the hash from it, so the stored row carries the exact payload the chain commits to
- `id` is the event's own `eventId` (it was a random UUID before)

A unique constraint on `(chain_id, chain_index)` stops two rows claiming one chain position,
and a check constraint requires sealed rows to carry the full chain column set (rows written
without integrity enabled keep all chain columns `NULL` and belong to no chain).

`audit_events` is append-only. The migration installs the trigger
`audit_events_append_only` on `BEFORE UPDATE OR DELETE`, which raises an error and aborts
the statement. An application or a database user with `UPDATE`/`DELETE` rights can no longer
rewrite or remove stored events in place. `TRUNCATE` is a table-owner operation and is not
blocked by the trigger — restrict who owns the table.

### One chain per writer

Each process (or replica) writes its own chain, identified by `chainId`. The Spring
auto-configuration reads `regulus.ai.observability.audit.integrity.chain-id`; when it is blank
a per-process id (`regulus-<pid>@<host>`) is generated, so two replicas never contend for the
same chain position by accident.

This is a deliberate choice over one shared chain across replicas. A single chain across
writers needs a serialisation point (a database sequence/row lock or a single writer behind a
queue) on every audited request, and one slow replica stalls the others. With one chain per
writer, writers never coordinate, and each chain verifies on its own; to audit the whole
deployment, verify each chain id in the table.

### Resuming after a restart

A restarted writer that is configured with the same `chain-id` continues the existing chain
instead of starting a new one. `DatabaseAuditSink` implements `ChainHeadStore`: it reads the
last committed `(chain_index, event_hash)` for a chain id. Pass that `ChainHead` to the
`HashChainAuditChain` constructor:

```java
DatabaseAuditSink sink = new DatabaseAuditSink(dataSource, 100, 1000);
String chainId = "regulus-eu-0";                    // stable across restarts
ChainHead head = sink.findHead(chainId).orElse(null);

HashChainAuditChain chain = new HashChainAuditChain(chainId, head, keyProvider);
AuditLogger logger = new AuditLogger(chain);
logger.addSink(sink);
```

`findHead` returns the durable (committed) position. If the previous process crashed before
flushing its last batch, the resumed chain starts after the last committed event, so the
stored chain stays contiguous. Events appended before and after the restart verify as one
chain. Use a chain id for one writer at a time: a concurrent second writer on the same chain
id fails its insert against the unique `(chain_id, chain_index)` constraint rather than
corrupting the chain.

When `DatabaseAuditSink` is registered as a bean, `ObservabilityAutoConfiguration` finds it
through `ObjectProvider<ChainHeadStore>` and resumes automatically.

### Kafka

`KafkaAuditSink.writeSealed` publishes the `SealedAuditEvent` JSON as the record value — the
same shape as the JSONL file — repeats the chain fields as headers (`chain-id`, `chain-index`,
`prev-hash`, `event-hash`, `key-id`, and `signature` when present), and keys the record on
`chainId`. Keying on chain id keeps every event of one writer's chain in a single partition
in append order, which is what the verifier needs.

To verify a chain read back from a topic, export the records in offset order as JSON Lines
and filter out any plain (unsealed) events:

```bash
kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic regulus.audit.events --from-beginning --timeout-ms 15000 \
  | jq -c 'select(has("eventHash"))' > topic-chain.jsonl

regulus audit verify topic-chain.jsonl
```

The file may contain several chains (one per writer on the topic); the verifier groups lines
by `chainId` and checks each chain independently. Order within each chain is the order the
partition delivered it — do not sort or shuffle a JSONL file before verifying it.

## Rejected events

An event is rejected before sealing when `eventId`, `correlationId`, `type` or `timestamp`
is missing, or when a string field is longer than its column allows (the limits live in
`AuditLimits`, covering the event fields and `details` values such as `userAgent`). Values
are never truncated during validation. In the dead-letter row, however, `event_id` and
`correlation_id` are truncated to 256 characters and `error_message` to 500 so the insert
can succeed; `event_hash` is computed over the full canonical event, so it still identifies
the original event.

A rejected event does not enter the chain, so it leaves no gap in `chainIndex`.
`AuditLogger` logs an `ERROR` naming the field and the limit (for example
`userAgent has 201 characters, limit is 200`) and notifies every registered
`AuditLogger.RejectionHandler`.

To keep rejected events, declare a handler bean; the auto-configuration registers every
`RejectionHandler` bean on the `AuditLogger`:

```java
@Bean
AuditLogger.RejectionHandler rejectionHandler(DataSource dataSource, MeterRegistry meterRegistry) {
    return new DatabaseRejectionHandler(dataSource, "default", meterRegistry);
}
```

Without a `MeterRegistry` (the two-argument constructor), the handler works the same way but does
not count dead-lettered events.

`DatabaseRejectionHandler` increments the `regulus.audit.dead_lettered` counter for each event
saved to `audit_dead_letters`, only after the `INSERT` succeeds, and each dead-lettered event also
logs a `WARN` with its `eventId` and reason. Alert when this counter grows: it means audit events
are being rejected.

Migration `V004__create_audit_dead_letters.sql` creates the `audit_dead_letters` table,
which `DatabaseRejectionHandler` writes to. The table stores identifiers (`event_id`,
`event_type`, `correlation_id`, `tenant_id`, `occurred_at`, `rejected_at`), the failed
check (`error_class`, `error_message`) and `event_hash`, the SHA-256 of the canonical
event JSON. It never stores the event contents: the hash identifies the event without
retaining its payload.

If the database is unavailable when an event is rejected, the `INSERT` fails (the logger
records the handler failure) and only the `ERROR` rejection line remains in the application
log: the counter does not increment and no `WARN` is logged.

## How an auditor verifies

### From a JSONL file

For the logging sink (or a file exported from anywhere else):

```bash
regulus audit verify ./prod-audit-2026-05-22.jsonl
# regulus audit verify: OK (12473 events)
```

### From Postgres

Grant the auditor read-only access and point the CLI at the database. No Regulus runtime is
needed; the CLI only reads `audit_events`.

```bash
# Scripts and CI (recommended): read the password from REGULUS_DB_PASSWORD
regulus audit verify \
  --jdbc-url jdbc:postgresql://db.internal:5432/regulus \
  --db-user regulus_auditor \
  --chain-id regulus-eu-0
# regulus audit verify: OK (12473 events)

# Interactive one-off check: pass --db-password with no value to prompt without echoing
regulus audit verify \
  --jdbc-url jdbc:postgresql://db.internal:5432/regulus \
  --db-user regulus_auditor \
  --db-password \
  --chain-id regulus-eu-0
```

- `--chain-id` selects the chain. When the table holds exactly one chain it can be omitted;
  when it holds several, the command prints the available chain ids and exits `2`.
- Supply the password with `REGULUS_DB_PASSWORD` (recommended for scripts and CI) or pass
  `--db-password` with no value to prompt without echoing; do not pass the password inline on
  the command line, where it appears in shell history, process listings and CI logs.
- Exit codes: `0` chain verified, `1` chain integrity broken (a mutated, reordered, missing or
  appended event, or a hash/prev-hash mismatch), `2` usage, connection, parse or missing-chain
  error. See the [CLI reference](../reference/cli.md).

What the verifier checks for each chain: `chainIndex` starts at 0 and is contiguous,
`previousEventHash` equals the predecessor's `eventHash`, the recomputed
`SHA-256(prev_hash | canonicalJson(event))` equals the stored `eventHash`, and every line of
one chain carries the same `chainId`.

## Retention

`audit_events` is append-only: the `audit_events_append_only` trigger rejects `UPDATE` and
`DELETE` for every role, so Regulus ships no job that deletes old rows and
`regulus.ai.persistence.audit.retention-days` does not exist. Setting a retention period
means retiring whole, already-archived chains at the storage layer. (Retention on the Kafka
audit topic is separate: `RegulusRetentionEventCompactor` summarises and expires topic events.)

`audit_events` is a plain table in the migrations (`V001`–`V003`); it is not partitioned by
default. The steps below assume each retention period is held in its own partition
(declarative partitioning by time) or its own table, because part of a chain cannot be removed
in place. For a single unpartitioned table the only alternatives are keeping every row or
archiving and replacing the whole table.

1. **Close a chain per period.** Give each period its own chain id (for example
   `regulus-eu-2026`). Every period starts at index 0 and can be retired on its own;
   deleting a prefix of a chain would leave the remaining events failing verification.
2. **Archive before deleting.** Export the period's sealed events (`event_json`, `chain_id`,
   `chain_index`, `prev_hash`, `event_hash`, `signature`, `key_id`, readable with
   `JdbcAuditChainReader`) to immutable storage with a retention lock, and keep the period's
   last `(chain_id, chain_index, event_hash)` with the archive as a checkpoint. Run
   `regulus audit verify` on the export before anything is removed.
3. **Retire the period at the source.** Drop the partition holding the retired period (in
   PostgreSQL `DROP TABLE` on the partition, or `ALTER TABLE audit_events DETACH PARTITION`
   then drop it) or `TRUNCATE` that one partition, as the table owner. The trigger guards
   `UPDATE` and `DELETE` only, so owner DDL is allowed, and chains in the partitions that
   remain still verify from index 0. `TRUNCATE audit_events` on the plain, unpartitioned table
   removes every row — use it only to retire everything, and only after every chain has been
   archived and verified.

The period must be at least the longest retention rule that applies to the records:

- **EU AI Act Art. 19** — providers keep the automatically generated logs of high-risk AI
  systems for at least six months after the system has been placed on the market or put into
  service, unless Union or national law provides otherwise.
- **Sector rules can require longer periods.** For example, FCA record-keeping rules under
  SYSC 9 and the MiFID Org Regulation Art. 72 set five years, extendable to seven. Check the
  rules that apply to your firm; the active profile's schedule (see `regulusComplianceMatrix`
  and the audit retention runbook) is the reference for the tenant.
- **Legal hold** — an archived period stays under the storage retention lock until the hold
  is released.

Erasure requests (#17) take the same route: a single event inside a chain cannot be removed
in place, so the affected period is archived and the whole period retired.

`audit_dead_letters` is not append-only, so its rows can be deleted individually; the
`rejected_at` index exists for that. Regulus ships no retention job or setting for this
table — configure it per deployment, with a window shorter than the `audit_events`
retention but at least as long as your incident investigation window. For example, with a
window chosen for illustration only:

```sql
DELETE FROM audit_dead_letters WHERE rejected_at < now() - INTERVAL '30 days'; -- example window
```

## Limits

- **A database administrator can still rewrite a whole chain.** The trigger stops in-place
  `UPDATE`/`DELETE`, and the hash chain makes any partial edit detectable, but someone who
  can replace every row from index 0 onward can produce a different self-consistent chain.
  Checkpoint the latest `(chain_id, chain_index, event_hash)` outside the database (an object
  store with retention lock or a transparency log) and compare it during audits. Regulus does
  not ship that checkpoint yet.
- **Retention and erasure (#17).** See [Retention](#retention): whole periods are archived
  and retired at the storage layer; per-event erasure inside a live chain is not supported.
- **Signature column.** `signature` and `key_id` are stored when the active chain provides
  them; per-event signing is tracked in
  [#23](https://github.com/esploro-group/regulus/issues/23).

The design decision is recorded in `docs/decisions/ADR-015-durable-audit-chain.md` in the
repository.
