# CLI (`regulus`)

The Regulus CLI scaffolds compliant ADK agents and sanity-checks
projects. Lives at `~/.regulus/bin/regulus` after install (see
[Install the CLI](../getting-started/install-cli.md)).

## Subcommands

### `regulus init <name>`

Scaffold a new ADK + Regulus agent project.

```bash
regulus init my-agent \
    --profiles=eu-ai-act,uk-gdpr,fca-sysc \
    --frameworks=nist-ai-rmf,iso-42001 \
    --grc-adapter=stdout \
    --region=europe-west2
```

Output:

```
my-agent/
├── build.gradle.kts          Regulus BOM + ADK + Spring Boot, wired
├── settings.gradle.kts
├── gradle.properties
├── .gitignore
├── README.md                 project README with run instructions
├── gradlew  gradlew.bat       shims; `gradle wrapper` materialises real wrapper
└── src/main/
    ├── java/<package>/AgentApplication.java   Spring Boot entrypoint
    ├── java/<package>/ChatController.java     POST /chat stub
    └── resources/
        ├── application.yaml   profiles, frameworks, grc, residency
        └── logback.xml
```

#### Flags

| Flag | Default | Description |
|---|---|---|
| `<name>` (positional) | — | Required. The directory and project name. |
| `--profiles`, `-p` | — | **Required.** Comma-separated `ComplianceProfile` ids. |
| `--frameworks`, `-f` | _empty_ | Comma-separated `GovernanceFramework` ids. |
| `--grc-adapter` | `stdout` | One of: `stdout`, `kafka`, `servicenow-irm`, `onetrust-ai-gov`, `metricstream`, `webhook`. |
| `--region` | `europe-west2` | Residency region pinned in `application.yaml`. |
| `--package` | `com.example.agent` | Java 21 package name for the generated sources. Invalid names return exit code `2` before scaffolding. |
| `--regulus-version` | bundled | Regulus version pinned in `build.gradle.kts`. |
| `--adk-version` | `2.0.0` (the ADK version this CLI was built against) | ADK version pinned in `build.gradle.kts`. |
| `--dir` | `.` | Parent directory to create the project under. |
| `--force` | `false` | Overwrite the target directory if it exists. |

#### Allowed values

**Profiles** (from `ComplianceProfiles`):

`eu-ai-act` · `gdpr` · `uk-gdpr` · `dora` · `nis2` · `fca-sysc` ·
`pra-ss1-23` · `pra-ss2-21` · `nhs-dspt` · `ehds`

**Frameworks** (from `GovernanceFrameworks`):

`nist-ai-rmf` · `nist-ai-rmf-600-1` · `nist-ai-rmf-agent-interop` ·
`iso-42001` · `iso-23894` · `iso-23053`

**GRC adapters**: see [GRC integration](../governance/grc/index.md).

### `regulus doctor`

Inspects a project directory and reports common configuration issues.
Same checks as the Gradle `regulusAdkDoctor` task, packaged for users
who don't have Gradle in front of them yet.

```bash
regulus doctor                  # current directory
regulus doctor --dir=my-agent   # specific directory
```

Output:

```
✓ build.gradle.kts present
✓ application.yaml present
✓ ADK dependency declared
✓ Regulus BOM / module declared
✓ Regulus YAML root present
✓ compliance section present
✓ profiles declared

regulus doctor: OK
```

Exit codes: `0` if all checks pass, `1` otherwise.

### `regulus audit verify <chain.jsonl>` / `regulus audit verify --jdbc-url <url>`

Verifies the integrity of an audit chain. This is the command an auditor or
security architect runs against a copy of a production audit log, or a
read-only connection to the `audit_events` table, to confirm tamper-evidence —
no Regulus runtime is required.

**Input.** Either a JSONL file or a Postgres database:

- `chain.jsonl` is a JSON Lines file with one sealed audit event per line.
  Each line is a `SealedAuditEvent`: the wrapped `AuditEvent`, the writer's
  chain id (`chainId`), its zero-based `chainIndex`, the SHA-256 hash of the
  previous event (`previousEventHash`), this event's hash (`eventHash`), and
  optional signature metadata. Regulus writes this format for the default
  logging sink and the `jsonl` sink when
  `regulus.ai.observability.audit.integrity.enabled=true`; the Kafka sink
  publishes the same JSON as the record value. Blank lines are ignored.
- `--jdbc-url <url>` reads the sealed events from `audit_events` (columns
  added by migration `V003`), ordered by `chain_index`. Supply the database
  password via `REGULUS_DB_PASSWORD` (recommended for scripts and CI) or pass
  `--db-password` with no value to prompt without echoing; do not pass the
  password inline on the command line (it leaks into shell history, process
  listings, and CI logs). `--db-user` is optional. `--chain-id <id>` selects
  the chain; when the table holds one chain the option can be omitted, when
  it holds several the command lists the available ids and exits `2`.

**What it checks.** For every chain (lines in one JSONL file are grouped by
`chainId`): events from different chain ids may not be interleaved in one
chain, `chainIndex` is contiguous from 0, `previousEventHash` links to the
predecessor's `eventHash`, and the recomputed SHA-256 hash of the event
matches the stored `eventHash`.

```bash
regulus audit verify ./prod-audit-2026-05-22.jsonl

# Non-interactive (recommended for scripts and CI; reads REGULUS_DB_PASSWORD):
regulus audit verify --jdbc-url jdbc:postgresql://db:5432/regulus \
  --db-user regulus_auditor --chain-id regulus-eu-0

# Interactive (prompts for the password without echoing):
regulus audit verify --jdbc-url jdbc:postgresql://db:5432/regulus \
  --db-user regulus_auditor --db-password --chain-id regulus-eu-0
```

Output on success:

```
regulus audit verify: OK (12473 events)
```

Output when the chain is broken:

```
regulus audit verify: FAILED — chain integrity broken
```

Exit codes for this subcommand: `0` = chain verified, `1` = chain integrity
broken, `2` = usage error (no source, both sources, `--chain-id` without
`--jdbc-url`), file not found, unknown chain id, I/O or database error, or a
line that does not parse (the error is printed to stderr). See
[Durable audit chain](../advanced/durable-audit-chain.md) for the schema and
how to verify a chain exported from Kafka.

For a ready-made valid and tampered chain you can run the verifier on, see [examples/audit-chain](https://github.com/esploro-group/regulus/tree/main/examples/audit-chain).

### `regulus policy test <rules> <fixtures>`

Evaluates a policy-language ruleset against fixture cases offline and reports pass or fail
per fixture.

- `rules` is a policy YAML file, or a directory of policy files (`*.yaml` / `*.yml`,
  recursive, merged in path order).
- `fixtures` is a fixture YAML file, or a directory of fixture files. Each fixture has a
  `name`, an `input` (tenant, jurisdiction, purpose, target, claims, attributes) and an
  `expect` (`effect` required; `rule`, `code` and `clause` optional).

```bash
regulus policy test src/main/resources/policies src/test/resources/policy-fixtures.yaml
```

Output on mixed results:

```
PASS  policy-fixtures.yaml::blocks a non-UK credit decision
FAIL  policy-fixtures.yaml::wrong expectation for customer support — expected effect=block, got allow
PASS  policy-fixtures.yaml::blocks a missing purpose
regulus policy test: 2 passed, 1 failed
```

Exit codes: `0` = every fixture passed, `1` = at least one fixture failed, `2` = a rules file,
fixture file or argument could not be read or validated (the error is printed to stderr).
The [policy language guide](../advanced/policy-language.md) documents the format.

### `regulus --version` / `--help`

Standard Picocli surface. Use `regulus <sub> --help` for per-subcommand
help, for example `regulus init --help`, `regulus audit verify --help` or
`regulus policy test --help`.

## Exit codes

| Code | Meaning |
|---|---|
| `0` | Success: command completed (`init` scaffolded the project; `audit verify` chain verified; `policy test` all fixtures passed). |
| `1` | Generic failure (`doctor` checks failed; `audit verify` chain integrity broken; `policy test` a fixture failed). |
| `2` | Usage or input error: `init` target directory exists (pass `--force` or pick a different name), unknown profile/framework/GRC adapter id, or for `audit verify` / `policy test` a missing file, I/O error, unparseable line, unknown/ambiguous chain id, unreachable database or invalid policy document. |

## Environment variables

The CLI itself has no required env vars. `REGULUS_DB_PASSWORD` is the
recommended way to supply the database password to
`regulus audit verify --jdbc-url` in scripts and CI (read whenever
`--db-password` is omitted); for interactive one-off checks, pass
`--db-password` with no value to prompt without echoing rather than passing
the password inline. The scaffolded project's `application.yaml` references
env vars for GRC adapter credentials — documented per-adapter in
[GRC integration](../governance/grc/index.md).

## What the CLI doesn't do

- **Run the scaffolded agent.** That's `./gradlew bootRun` inside the
  generated project (after `gradle wrapper`).
- **Publish to Maven Central.** Releases are CI-driven from
  `.github/workflows/release.yml`.
- **Talk to your GRC tool directly.** The scaffold wires the
  configured adapter; the running agent talks to the tool.
- **Touch existing source code.** `regulus init` always creates a new
  directory; it never edits files outside it.
