# ADR-015: Durable Audit Chain in Postgres

## Status

Accepted

## Context

Regulus seals audit events into a SHA-256 hash chain (`HashChainAuditChain`) and verifies it
offline (`regulus audit verify`), but the chain was only written to the application log. The
database sink dropped the chain fields: `audit_events` had no columns for the chain index or
hashes and nothing prevented `UPDATE` or `DELETE`; the Kafka sink also received only the bare
event. The in-memory chain restarted from genesis on every process start, and every replica
kept its own unconnected chain.

For a control that must satisfy EU AI Act Art. 12 logging and FCA record-keeping, the chain
has to be stored where it can be verified later by someone who does not trust the
application.

## Decision

1. **Chain identity on the sealed event.** `SealedAuditEvent` gains `chainId`.
   `HashChainAuditChain.chainId()` names the chain it appends to; loading legacy JSONL
   without `chainId` defaults to `"default"`. Verification requires all events in one list to
   share a chain id.
2. **One chain per writer.** Each process/replica appends to its own chain id
   (`regulus.ai.observability.audit.integrity.chain-id`, generated per process when unset).
   Writers do not coordinate; each chain verifies on its own.
3. **Resume from the durable head.** `ChainHeadStore.findHead(chainId)` returns the last
   committed `ChainHead` (`chainIndex`, `eventHash`). `HashChainAuditChain(chainId, head,
   keyProvider)` continues at `head.nextIndex()` with `head.eventHash()` as the previous
   hash. `DatabaseAuditSink` implements `ChainHeadStore` from `audit_events`, and the Spring
   auto-configuration resumes the chain when a `ChainHeadStore` bean is present.
4. **Schema (`V003__audit_events_chain.sql`).** Add `tenant_id` (default `default`),
   `jurisdiction`, `chain_id`, `chain_index`, `prev_hash`, `event_hash`, `signature`,
   `key_id` and `event_json` to `audit_events`. Unique `(chain_id, chain_index)`; check
   constraint that sealed rows carry the full chain column set and unsealed rows none; an
   append-only trigger rejects `UPDATE` and `DELETE`.
5. **Sealed payload persisted.** `DatabaseAuditSink.writeSealed` stores the canonical event
   JSON (`CanonicalAuditJson`, the same mapper the hash uses) in `event_json`, and the row
   `id` becomes the event's `eventId`. `JdbcAuditChainReader` reconstructs
   `SealedAuditEvent`s from these columns so the same verifier applies to JSONL and Postgres.
6. **Kafka carries the sealed wrapper.** `KafkaAuditSink.writeSealed` publishes the
   `SealedAuditEvent` JSON as the value, adds chain headers and keys on `chainId` so a
   chain stays in one partition in order. A chain read from a topic is exported as JSONL and
   verified with the same command.
7. **CLI reads Postgres directly.** `regulus audit verify --jdbc-url ... [--chain-id ...]`
   reads `audit_events` with a read-only connection (`REGULUS_DB_PASSWORD` or
   `--db-password`).

## Consequences

- A sealed event written through `DatabaseAuditSink` keeps its chain position and hashes;
  `regulus audit verify` passes on the chain read from Postgres, after a restart, and with
  two writers storing independent chains.
- `UPDATE` and `DELETE` on `audit_events` fail. `TRUNCATE` is still possible for the table
  owner (and is used by tests to reset state).
- Unsealed writes (integrity disabled) keep working: chain columns stay `NULL`.
- A rejected sealed write (for example a row with a null `correlation_id`) leaves a gap in
  the stored chain, which verification reports; the database sink already retried and
  rejected only the bad event.
- The CLI shadow jar now bundles the PostgreSQL JDBC driver.
- A database administrator who can replace every row from index 0 can still produce a
  self-consistent chain; external checkpoints of chain heads are required to close that and
  are not shipped yet.

## Alternatives Considered

- **Single shared chain across replicas with database-assigned order.** Requires a lock or
  sequence per event (or a single writer queue), serialising all writers and coupling their
  latency. Rejected: per-writer chains verify just as well and keep writes independent.
- **Storing only the indexed columns and rebuilding the hashed event.** `AuditEvent` fields
  such as `operation`, `message` and `metadata` were not stored, and round-tripping nested
  detail values through columns can change their canonical JSON. Storing the exact canonical
  JSON that was hashed avoids both problems.
- **A separate `audit_chain` table.** Splitting chain columns from event columns requires a
  join for verification and allows the two halves to diverge; columns on `audit_events` keep
  each row self-contained under one insert.
- **`RULE`/permission-only append-only enforcement.** Triggers fire for every role including
  table owners and need no role provisioning; permissions alone depend on deployment.
- **External transparency log / object-store checkpoint now.** Worth doing later; out of
  scope here because it adds an external dependency to the write path.

## References

- Issue: https://github.com/esploro-group/regulus/issues/31
- [Durable audit chain guide](../../documentation/docs/advanced/durable-audit-chain.md)
- [Security architecture](../../documentation/docs/advanced/security-architecture.md#audit-integrity)
- `platform/core/regulus-ai-persistence/src/main/resources/db/migration/V003__audit_events_chain.sql`
