# Registering an autoxgb model

This page explains, for a model-risk officer and the platform engineer who
runs `regulus-server`, how an [AutoXGBoost (`autoxgb`)](https://github.com/esploro-group/autoxgb)
model is exported, loaded into Regulus, and assigned the risk tier that
controls which agents can call it.

It is part 3 of 3 in the model inventory series:

1. **Part 1 ([#218](https://github.com/esploro-group/regulus/issues/218))**:
   `AutoxgbInventoryReader` reads an `autoxgb` inventory JSON record into a
   `ModelRegistryEntry` in `regulus-ai-model-registry`.
2. **Part 2 ([#219](https://github.com/esploro-group/regulus/issues/219))**:
   `regulus-server serve --model-inventory <file>` loads those records at
   startup and registers each `model_id` for runtime enforcement.
3. **Part 3 ([#220](https://github.com/esploro-group/regulus/issues/220))**:
   This guide — who decides the risk tier, how that decision reaches the
   agent, and the open design question on unifying Regulus's two tier scales.

## Who decides the risk tier?

**The institution chooses the tier.** Neither `autoxgb` nor Regulus decides
how risky a model is for you:

- `autoxgb` exports technical evidence (training window, features, validation
  metrics, calibration, monitoring PSI, version history) and leaves all six
  governance fields `null`, listing them in both `missing` and
  `requires_institution_input`:
  - `intended_use`
  - `accountable_owner`
  - `approver`
  - `risk_tier`
  - `autonomy`
  - `human_involvement`
- `AutoxgbInventoryReader` never invents a tier. It explicitly sets
  `riskTier(null)` and `status(ModelStatus.DEVELOPMENT)`, and copies
  `missing` into `metadata.requires_institution_input`.
- `regulus-server serve --model-inventory` never promotes a model on its own.
  Without an explicit `--model-tier`, the model is registered as
  `EXPERIMENTAL`.

Under PRA SS1/23, the firm's model-risk function (typically Second Line of
Defence) assigns materiality based on intended use, complexity, and reliance.
Under the EU AI Act, the deployer classifies the actual use against Annex III.
Regulus enforces the tier once your institution has made and recorded that
decision.

## End-to-end walkthrough

### 1. Export the inventory record from `autoxgb`

Run `autoxgb` in your model workspace to export the model's inventory record
as JSON conforming to `docs/schemas/inventory.schema.json`:

```bash
autoxgb inventory credit_default_v1 --json > credit_default_v1.json
```

See the [`autoxgb` model-risk guide](https://github.com/esploro-group/autoxgb/blob/707b3b85a68ab02c389a97468b82548ae13c2131/docs/model-risk.md#model-inventory)
for the exact meaning of every field in the exported record.

A trimmed view of the fixture in
`platform/core/regulus-ai-model-registry/src/test/resources/autoxgb/credit_default_inventory.json`:

```json
{
  "model_id": "credit_default_v1",
  "technology": "XGBoost",
  "task": "binary",
  "source_sha256": "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0",
  "version_history": [
    {
      "model_id": "credit_default_v1",
      "created_at": "2025-07-01T12:00:00Z",
      "autoxgb": "0.2.0",
      "xgboost": "2.1.4",
      "git_commit": "707b3b85a68ab02c389a97468b82548ae13c2131"
    }
  ],
  "intended_use": null,
  "accountable_owner": null,
  "approver": null,
  "risk_tier": null,
  "autonomy": null,
  "human_involvement": null,
  "missing": [
    "intended_use",
    "accountable_owner",
    "approver",
    "risk_tier",
    "autonomy",
    "human_involvement"
  ],
  "requires_institution_input": [
    "intended_use",
    "accountable_owner",
    "approver",
    "risk_tier",
    "autonomy",
    "human_involvement"
  ]
}
```

### 2. What `AutoxgbInventoryReader` maps

When Regulus reads that JSON file via
`group.esploro.regulus.registry.AutoxgbInventoryReader.read(Path)`:

| `autoxgb` JSON field | `ModelRegistryEntry` field | Notes |
| --- | --- | --- |
| `model_id` | `modelId`, `name` | Must be non-blank when loaded by `regulus-server`. |
| `version_history[-1].autoxgb` | `version` | Taken from the last entry in `version_history`, or `null` if empty. |
| `task` | `type` | `CLASSIFICATION` for `binary`, `multiclass`, `classification`, `binary_classification`, or `multiclass_classification`; `REGRESSION` for `regression`. Any other value throws `IllegalArgumentException`. |
| `intended_use` | `description` | `null` when absent. |
| `accountable_owner` | `ownership.modelOwner` | `null` when absent. |
| `approver` | `ownership.validationTeam` | `null` when absent. Other `Ownership` fields are `null` / empty. |
| `source_sha256` | `dataLineage` | Single-element list when present, otherwise empty. |
| *(not mapped)* | `riskTier` | Always `null` — the institution sets it. |
| *(fixed)* | `status` | Always `ModelStatus.DEVELOPMENT`. |
| *(entire JSON object)* | `metadata.autoxgb` | Full raw record preserved for audit/review. |
| `missing` | `metadata.requires_institution_input` | List of governance fields still awaiting institution input. |

### 3. Build and start `regulus-server` with `--model-inventory`

Build the runnable JAR if you have not already:

```bash
./gradlew :platform:server:regulus-server:shadowJar
```

Start the server pointing `--model-inventory` at the exported file
(repeatable for multiple models):

```bash
java -jar platform/server/regulus-server/build/libs/regulus-server-*.jar serve \
  --profiles uk-gdpr,pra-ss1-23 \
  --model-inventory credit_default_v1.json
```

At startup, `regulus-server` prints one line per loaded inventory model to
`stderr` showing its ID, assigned runtime tier, and the institution fields
still missing:

```text
model-inventory: credit_default_v1 tier=EXPERIMENTAL requires_institution_input=[intended_use, accountable_owner, approver, risk_tier, autonomy, human_involvement]
```

Because no `--model-tier` was passed, `credit_default_v1` is registered as
`EXPERIMENTAL`. That ensures a model never receives a looser enforcement
tier simply by appearing in an inventory file.

### 4. Assign the institution's approved tier with `--model-tier`

Once your model-risk committee has approved a tier for the model, pass it
explicitly with `--model-tier <model_id>=<TIER>` (comma-separated when
setting multiple models):

```bash
java -jar platform/server/regulus-server/build/libs/regulus-server-*.jar serve \
  --profiles uk-gdpr,pra-ss1-23 \
  --model-inventory credit_default_v1.json \
  --model-tier credit_default_v1=REGULATED
```

The startup line now reflects the chosen tier:

```text
model-inventory: credit_default_v1 tier=REGULATED requires_institution_input=[intended_use, accountable_owner, approver, risk_tier, autonomy, human_involvement]
```

If an agent whose `--tenant-tier` ceiling is `STANDARD` tries to call
`credit_default_v1` (`REGULATED`), `RegulusModelRiskPlugin` blocks the call
with code `model_tier_exceeded`. If a model is not in the registry at all,
`RegulusModelRiskPlugin` fails closed and blocks the call with code
`model_unregistered`.

### 5. Fail-closed startup on bad inventory files

If an inventory file cannot be read, is invalid JSON, has an unsupported
`task`, or is missing `model_id`, `regulus-server` refuses to start (exit
code `2`) and prints an error naming the file:

```text
regulus-server: Failed to read model inventory broken-inventory.json: ...
```

## Two registries and two tier scales today

Regulus currently has **two separate model registries** with **two separate
tier enums**, and nothing in code maps one to the other:

1. **Governance inventory (`regulus-ai-model-registry`)**:
   `group.esploro.regulus.registry.ModelRegistry` stores
   `ModelRegistryEntry` records for PRA SS1/23 documentation and validation
   tracking. Its tier enum is `ModelRegistryEntry.RiskTier`:

   | `RiskTier` | Level | Meaning in code (`ModelRegistryEntry.java`) |
   | --- | --- | --- |
   | `TIER_1` | 1 | High materiality — direct customer impact, financial decisions |
   | `TIER_2` | 2 | Medium materiality — indirect customer impact |
   | `TIER_3` | 3 | Low materiality — internal operations, limited impact |
   | `TIER_4` | 4 | Minimal risk — monitoring, reporting only |

   Note: `ModelRegistryEntry.Builder` defaults `riskTier` to `TIER_3` when a
   caller does not set it, whereas `AutoxgbInventoryReader` explicitly calls
   `.riskTier(null)`.

2. **Runtime enforcement (`regulus-ai-adk-plugins` and `regulus-server`)**:
   `group.esploro.regulus.adk.plugins.ModelRegistry` maps each `model_id` to
   a `RegulusModelRiskPlugin.Tier`. At runtime, `RegulusModelRiskPlugin`
   compares the model's tier against the tenant ceiling using enum ordinal
   order (`modelTier.compareTo(tenantTier) > 0` blocks):

   | `Tier` | Position (least → most restrictive) | Current analogy in docs |
   | --- | --- | --- |
   | `EXPERIMENTAL` | 0 | Minimal risk, dev / internal |
   | `STANDARD` | 1 | Limited risk |
   | `REGULATED` | 2 | Adjacent to high-risk (regulated use) |
   | `HIGH_RISK` | 3 | High-risk (Annex III) |

   `regulus-server --model-inventory` reads the JSON with
   `AutoxgbInventoryReader`, takes the `model_id` and `missing` fields, and
   registers the model **only** in the runtime enforcement registry.

## Design question: mapping `RiskTier` to `Tier`

Nothing in Regulus currently converts `ModelRegistryEntry.RiskTier` to
`RegulusModelRiskPlugin.Tier`. Before adding any mapping in code, a
maintainer and a model-risk reviewer should agree on the table below — this
section is a **proposal only**, not implemented behaviour.

### Proposed mapping

| `ModelRegistryEntry.RiskTier` (SS1/23) | Proposed `RegulusModelRiskPlugin.Tier` (runtime) | Rationale |
| --- | --- | --- |
| `TIER_1` | `HIGH_RISK` | Direct customer impact / financial decisions require the highest tenant ceiling and strictest oversight. |
| `TIER_2` | `REGULATED` | Medium materiality / indirect customer impact aligns with regulated use. |
| `TIER_3` | `STANDARD` | Low materiality / internal operations aligns with standard runtime controls. |
| `TIER_4` | `EXPERIMENTAL` *(needs review — see below)* | Minimal risk / monitoring and reporting only. |

### Open questions for review

1. **`TIER_4` vs `EXPERIMENTAL`:** In SS1/23, `TIER_4` is a minimal-risk
   production model (monitoring, reporting only). In `RegulusModelRiskPlugin`,
   `EXPERIMENTAL` is the *lowest* ceiling — any tenant (`EXPERIMENTAL`,
   `STANDARD`, `REGULATED`, or `HIGH_RISK`) can call it. Confirm whether
   minimal-risk monitoring models should share the same runtime level as
   unreviewed/experimental models, or whether `TIER_4` should map to
   `STANDARD` (with a separate gate for unapproved models).
2. **Default mismatch:** `ModelRegistryEntry.Builder` defaults `riskTier` to
   `TIER_3`, while `regulus-server --model-inventory` defaults omitted
   `--model-tier` values to `EXPERIMENTAL`. If a mapping is added later, an
   unset `riskTier` (`null`) must **never** silently fall back to `TIER_3` or
   a looser runtime tier — it should remain explicit or fail closed.
3. **SS1/23 materiality vs EU AI Act classification:** A model can be
   `TIER_1` under SS1/23 (high financial materiality) while not being Annex
   III high-risk under the EU AI Act, or vice versa. If both rulebooks are
   compressed into one runtime `Tier`, confirm the policy rule is always to
   take the stricter of the two.
4. **Source of truth:** Should `--model-tier` remain mandatory when loading
   an inventory file that already has a non-null `risk_tier`, or should the
   CLI override the record only when passed explicitly?

## Related pages

- [Risk tiers](../concepts/risk-tiers.md)
- [RegulusModelRiskPlugin](../plugins/model-risk.md)
- [PRA SS1/23](../compliance/uk/pra-ss1-23.md)
- [Other ADK languages (`regulus-server`)](../getting-started/other-languages.md)
