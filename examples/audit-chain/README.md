# Sample audit chain for `regulus audit verify`

This directory contains a small, self-contained example of Regulus's hash-chained audit
trail and its offline verifier. All ids and data are made up — there is no real personal
data here.

- `chain.jsonl` — four sealed events in one chain (`demo-chain`): an agent invocation,
  a policy evaluation, an LLM call and a privacy redaction. Each line is one
  `SealedAuditEvent`, sealed in order with `HashChainAuditChain.append(...)`.
- `chain-tampered.jsonl` — the same chain, but the third event's `outcome` was changed
  from `SUCCESS` to `BLOCKED` while every hash was left as it was. This is what an edit
  after the fact looks like.

## Run it

Build the CLI jar from the repository root, then verify both files:

```bash
./gradlew :platform:cli:regulus-cli:shadowJar
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar audit verify examples/audit-chain/chain.jsonl
echo "exit=$?"
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar audit verify examples/audit-chain/chain-tampered.jsonl
echo "exit=$?"
```

Expected output:

```
# chain.jsonl
regulus audit verify: OK (4 events)
exit=0

# chain-tampered.jsonl
regulus audit verify: FAILED — chain integrity broken
  first broken event: chainIndex=2 reason=event-hash mismatch
exit=1
```

The tampered file's report names the exact event whose recorded hash no longer matches
its content (`chainIndex=2` is the zero-based third event — the one whose `outcome` was
changed).

## What the hash chain proves — and what it doesn't

Each sealed event records the hash of the previous event and a hash of its own content.
The verifier recomputes those hashes, so it detects **edits** to an event, **reordering**,
and **gaps** (a missing event breaks the `chainIndex` / previous-hash link).

It does **not** prove who wrote the log, or that the events are truthful: these sample
events are unsigned (`signature: null`, `keyId: ""`), so anyone with write access could
rebuild a consistent chain from scratch. Signing events binds them to a key (see #23);
the hash chain alone only makes undetected tampering after the fact difficult.
