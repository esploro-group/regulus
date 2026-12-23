# YAML configuration

Every property under `regulus.*` consumed by the Spring Boot starter.

## `regulus.compliance.profiles`

List of profile ids to activate. The composite picks the *stricter* of
any conflicting setting.

Allowed values: `eu-ai-act`, `gdpr`, `uk-gdpr`, `dora`, `nis2`, `fca-sysc`,
`pra-ss1-23`, `pra-ss2-21`, `nhs-dspt`, `ehds`.

```yaml
regulus:
  compliance:
    profiles: [eu-ai-act, uk-gdpr, fca-sysc]
```

## `regulus.adk.name`

Default: `regulus-agent`. The agent name registered on the ADK `App`.

## `regulus.adk.session-service`

| Property | Default | Notes |
|---|---|---|
| `kind` | `in-memory` | `in-memory` \| `vertex-ai` \| `firestore` |
| `project-id` | — | Required for `vertex-ai` / `firestore` |
| `location` | — | Required; must be in residency allowlist |
| `cmek-key-name` | — | Required if profile requires CMEK |

## `regulus.adk.audit`

| Property | Default | Notes |
|---|---|---|
| `sink` | `stdout` | `stdout` \| `kafka` (or custom bean) |
| `kafka-topic` | `audit.regulus.v1` | Used when sink is `kafka` |

## `regulus.adk.kill-switch`

| Property | Default | Notes |
|---|---|---|
| `enabled` | `true` | |
| `dual-control` | `true` | |

## `regulus.adk.residency`

| Property | Default | Notes |
|---|---|---|
| `allowed-regions` | — | When empty, falls back to the composite profile's allowlist |
| `require-cmek` | `false` | OR'd with the profile setting |

## `regulus.adk.model-risk`

| Property | Default | Notes |
|---|---|---|
| `tenant-tier` | `STANDARD` | `EXPERIMENTAL` \| `STANDARD` \| `REGULATED` \| `HIGH_RISK` |

## `regulus.adk.dev-server`

| Property | Default | Notes |
|---|---|---|
| `enabled` | `false` | Enables the optional `google-adk-dev` UI |
| `port` | `8081` | |

## `regulus.grc.*`

GRC adapters are opt-in. Each enabled adapter is health-checked at startup; a failed
check fails the context.

| Property | Default | Notes |
|---|---|---|
| `regulus.grc.stdout` | `false` | Logs each envelope to stdout |
| `regulus.grc.servicenow-irm.enabled` | `false` | |
| `regulus.grc.servicenow-irm.base-uri` | — | Required when enabled |
| `regulus.grc.servicenow-irm.username` | — | Used when `bearer-token` is absent |
| `regulus.grc.servicenow-irm.password` | — | Secret; see below |
| `regulus.grc.servicenow-irm.bearer-token` | — | Secret; takes precedence over username/password |
| `regulus.grc.onetrust-ai-gov.enabled` | `false` | |
| `regulus.grc.onetrust-ai-gov.base-uri` | — | Required when enabled |
| `regulus.grc.onetrust-ai-gov.api-key` | — | Secret; see below |
| `regulus.grc.metricstream.enabled` | `false` | |
| `regulus.grc.metricstream.base-uri` | — | Required when enabled |
| `regulus.grc.metricstream.auth-token` | — | Secret; see below |
| `regulus.grc.metricstream.intake-app-name` | `AIControlEvidence` | |
| `regulus.grc.webhook.enabled` | `false` | |
| `regulus.grc.webhook.endpoint` | — | Required when enabled |
| `regulus.grc.webhook.hmac-key-hex` | — | Secret (hex-encoded HMAC-SHA256 key); see below |
| `regulus.grc.outbox-dir` | — | File outbox root; when set, adapters deliver through `ReliableEvidenceDelivery` |
| `regulus.grc.outbox-drain-interval` | `5s` | How often pending outbox entries are retried |

## `regulus.ai.security.api-key`

Inbound API-key authentication (`ApiKeyFilter`). Only the SHA-256 digest of each key is
configured, never the key. See
[Production hardening](../advanced/production-hardening.md#api-keys) for how to mint a key.

| Property | Default | Notes |
|---|---|---|
| `enabled` | `false` | Turns the filter on |
| `header-name` | `X-API-Key` | Request header that carries the key |
| `keys[].id` | — | Required. Names the caller in logs (MDC `apiKeyId`, `authSubject=api-key:<id>`) and audit events (`userId`, `metadata.apiKeyId`) |
| `keys[].sha256` | — | Required. 64-character hex SHA-256 of the key (UTF-8) |
| `keys[].scopes` | `[]` | For example `mcp:invoke`, `a2a:invoke`; `admin` grants every scope |
| `keys[].expires-at` | — | ISO-8601 instant; the key is rejected from then on |
| `scope-rules[].path` / `.scope` | see below | Ant-style path and the scope it needs; first match wins. Setting the list replaces the defaults |
| `valid-keys` | `[]` | **Deprecated.** Plaintext keys; still accepted (ids `legacy-0`, `legacy-1`, ... with the `admin` scope) and logged as deprecated at start-up |

Default scope rules: `/mcp/**` needs `mcp:invoke`, `/a2a/**` and `/tasks` need `a2a:invoke`,
`/actuator/**` needs `admin`. A path no rule matches needs a valid key but no scope. A missing
key gets 401; an unknown or expired key, or one without the scope, gets 403. Bad entries
(missing id, malformed digest, repeated id or key) stop the application from starting.

```yaml
regulus:
  ai:
    security:
      api-key:
        enabled: true
        keys:
          - id: billing-service
            sha256: <64-hex SHA-256 of the key>   # printf %s "$KEY" | sha256sum
            scopes: [mcp:invoke]
            expires-at: 2027-06-30T00:00:00Z
```

To check keys against your own store or gateway, declare an `ApiKeyResolver` bean; it
replaces the default `HashedApiKeyStore`, and the filter still enforces expiry and scopes on
the principal it returns.

## Secrets

Credentials are never written to `application.yml`. Supply them from a secret manager
through any of the three sources below; the property name is the same in every case.
You can use environment variables (`REGULUS_GRC_WEBHOOK_HMAC_KEY_HEX` is bound to
`regulus.grc.webhook.hmac-key-hex`).

| Property | What it is |
|---|---|
| `regulus.grc.servicenow-irm.password` | ServiceNow IRM basic-auth password |
| `regulus.grc.servicenow-irm.bearer-token` | ServiceNow IRM OAuth2 access token |
| `regulus.grc.onetrust-ai-gov.api-key` | OneTrust AI Governance API key |
| `regulus.grc.metricstream.auth-token` | MetricStream bearer token |
| `regulus.grc.webhook.hmac-key-hex` | Hex-encoded HMAC-SHA256 secret for webhook signing |
| `regulus.ai.security.api-key.valid-keys` | Deprecated plaintext API keys for the inbound `ApiKeyFilter`; use `api-key.keys` with SHA-256 digests instead |
| `regulus.ai.security.mtls.trust-store-password` | Password of the mTLS trust store |
| `regulus.ai.security.mtls.key-store-password` | Password of the mTLS key store |

All of them are masked as `******` in `/actuator/configprops` and `/actuator/env`,
regardless of the endpoint's `show-values` setting, as long as the source is in the
environment. Masking is keyed on the property name, so it works for values supplied
through any source below.

### 1. Mounted files (`configtree:`)

The Kubernetes Secret volume pattern: each file name is the property name and the file
content is the value. Point Spring Boot at the mount directory:

```yaml
spring:
  config:
    import: configtree:/etc/regulus/secrets/
```

With a Secret volume mounted at `/etc/regulus/secrets`, writing the files
`regulus.grc.onetrust-ai-gov.api-key` and `regulus.ai.security.api-key.valid-keys[0]`
supplies the OneTrust key and the first accepted API key. Keep the volume
`readOnly: true`.

### 2. Environment variables

Kubernetes `secretKeyRef` (or your platform's equivalent) injects the variables; relaxed
binding maps them to the property names:

```yaml
env:
  - name: REGULUS_GRC_METRICSTREAM_AUTH_TOKEN
    valueFrom:
      secretKeyRef:
        name: regulus-secrets
        key: metricstream-auth-token
```

For list properties use the indexed form, e.g. `REGULUS_AI_SECURITY_API_KEY_VALID_KEYS_0`.

### 3. Secret manager through Spring Cloud

Spring Cloud Vault, Google Cloud Secret Manager and AWS Secrets Manager all integrate
with Spring Boot's `spring.config.import`. For example with Spring Cloud Vault:

```yaml
spring:
  config:
    import: vault://secret/regulus
```

See [Production hardening](../advanced/production-hardening.md#secrets-management) for
the Vault configuration. The starter does not depend on any Spring Cloud module; add the
one matching your secret manager.

## Reliable delivery (`regulus.grc.outbox-dir`)

When `regulus.grc.outbox-dir` is set, each enabled GRC adapter is wrapped in a
`ReliableEvidenceDelivery` and a background drain thread starts:

1. The envelope is written to `<outbox-dir>/<vendor-id>/pending/<id>.json` (temp file +
   atomic move) before the first delivery attempt, and removed only after a 2xx.
2. A transient failure (transport error, 429, 5xx) is rescheduled for
   `max(exponential backoff, Retry-After)` — 1s, 2s, 4s, … capped at 5 minutes, 5 attempts
   by default. `emit` returns normally, so the agent invocation is not blocked.
3. A permanent failure (other 4xx) or an entry that reaches the retry cap moves to
   `<outbox-dir>/<vendor-id>/dead-letter/` and raises a `grc-evidence-dead-lettered`
   audit event with the vendor, evidence event id, control, attempts and reason.

Delivery is at-least-once; receivers should de-duplicate on `eventId`. Without
`outbox-dir` an adapter makes a single attempt and the governance plugin records a
`grc-adapter-failure` audit event on failure. See
[reliable delivery](../governance/grc/index.md#reliable-delivery-outbox-retry-dead-letter).
