# Policy language

Regulus policies are written as YAML documents in one small, strict format: the **Regulus
policy language**. A policy set is an ordered list of rules; each rule matches facts about a
call (tenant, jurisdiction, purpose, target, identity claims, attributes) and then allows
the call, blocks it or requires human confirmation, citing the regulation clause it enforces.

The same format drives the built-in profile guards and a firm's own rules, and it can be
evaluated offline in tests without an ADK runtime.

## Where it fits

- `RegulusPolicyPlugin` asks a `PolicyDecider` for a decision on every model and tool call.
- `PolicyDecider.fromPolicySet(PolicySet)` evaluates a policy set against the call's
  `PolicyContext`.
- `PolicyDecider.fromProfile(profile)` evaluates the shipped rules for the three built-in
  mechanisms the profile binds (see [Built-in rules](#built-in-rules)).
- `regulus policy test` and the Gradle `regulusPolicyCompile` task validate and test rules
  offline.

The module is `platform/core/regulus-ai-policy-language`, exported through the BOM as
`group.esploro:regulus-ai-policy-language` and transitively by `regulus-ai-adk-plugins`. It
depends only on SnakeYAML.

## Document shape

```yaml
apiVersion: regulus.esploro.io/v1
kind: PolicySet
metadata:
  id: acme-credit-policy          # lowercase letters, digits, '.', '_', '-'
  version: "2026.12.1"            # quoted: unquoted 2026.12.1 would be read as a number
  title: Acme credit decision policy
spec:
  rules:
    - id: uk-credit-decision-only
      description: Only UK credit officers may run the credit decision tool.
      clause: "UK GDPR Art. 5(1)(b)"
      when:
        tenant: [acme-uk, acme-holding]
        jurisdiction: UK
        purpose: CREDIT_DECISION
        target:
          kind: tool
          id: credit_decision
        claims:
          roles: [credit-officer, approver]
          principal_type: HUMAN
        attributes:
          channel: branch
      then:
        effect: block
        code: outside_uk_credit_policy
        reason: Credit decisions are restricted to UK credit officers.

    - id: model-not-customer-facing
      clause: "FCA Consumer Duty FG22/5"
      when:
        target:
          kind: model
          id: gemini-2.5-pro
        attributes:
          customer_facing: "true"
      then:
        effect: require_confirmation
        code: customer_facing_model
        reason: Customer-facing output from this model needs human sign-off.

    - id: allow-uk-support
      clause: "UK GDPR Art. 6(1)(f)"
      when:
        purpose: CUSTOMER_SUPPORT
      then:
        effect: allow
        code: uk_support
        reason: Support calls are allowed with a recorded lawful basis.
```

Required: `apiVersion`, `kind`, `metadata.id`, `metadata.version`, at least one rule, each
rule's `id` and `then`. Rule ids must be unique inside a set. `title` and `description` are
documentation only.

Quote anything that YAML could read as a date, version number or boolean in a metadata
field or identifier: `version: "2026.12.1"`, `purpose: "2024"`. Identifier fields
(`tenant`, `jurisdiction`, `purpose`, `target.kind`, `target.id` and claim values) must be
strings — an unquoted boolean (`jurisdiction: NO`) or number is rejected with a quoting
hint, because YAML 1.1 reads `NO` as `false` and `010` as octal `8`. Quote such values:
`jurisdiction: "NO"`. In `attributes`, `true` and `false` are accepted (other YAML 1.1
boolean spellings such as `yes`/`no` and numbers with a leading zero are rejected);
numbers and booleans are compared as text.

## Matching

A rule's `when` block constrains any of seven fields. A rule matches only when **every**
condition present in `when` matches; an omitted field does not constrain the call, and a
rule with no `when` matches every call.

| Field | Matched against | Example |
|---|---|---|
| `tenant` | caller tenant (`regulus.tenant`) | `tenant: acme-uk` |
| `jurisdiction` | caller jurisdiction (`regulus.jurisdiction`) | `jurisdiction: UK` |
| `purpose` | purpose code of the call | `purpose: CREDIT_DECISION` |
| `target.kind` | `model` or `tool` | `target: { kind: model }` |
| `target.id` | model id or tool name | `target: { id: credit_decision }` |
| `claims.<name>` | identity claims, e.g. `roles`, `purposes`, `lawful_bases`, `principal_type`, `identity.adapter`, or an adapter extension | `claims: { roles: credit-officer }` |
| `attributes.<name>` | request attributes as strings, e.g. `vulnerable_customer`, `automated_legal_effect` | `attributes: { vulnerable_customer: "true" }` |
| `args.<name>` | tool arguments of a `tool` call, e.g. `amount` or a nested `order.total` | `args: { amount: { gt: 10000 } }` |

Each condition takes one of three value forms:

- a single value — the field has that value;
- a list — the field has at least one of those values (for a set-valued claim such as
  `roles`, any value present matches);
- `{absent: true}` — the field is missing or blank.

Under `args`, a condition can also be a numeric comparison; see
[Numeric conditions on tool arguments](#numeric-conditions-on-tool-arguments).

### Where the input comes from

The ADK plugins and `PolicyContextBridge` publish identity facts as `regulus.*` attributes on
`PolicyContext`; the mapping to the fields above is fixed:

- `regulus.tenant`, `regulus.jurisdiction`, `regulus.target_kind`, `regulus.target_id` and
  the purpose code map to their dedicated fields;
- any other `regulus.<name>` attribute becomes the claim `<name>`;
- `regulus.claims.<name>` becomes the claim `<name>` (adapter-specific extensions);
- comma-separated values in a claim (roles, purposes, lawful bases) are split into separate
  claim values;
- every other attribute is a request attribute.

`PolicyContextBridge` sets `regulus.tenant`, `regulus.jurisdiction`, `regulus.principal_type`,
`regulus.roles`, `regulus.purposes`, `regulus.lawful_bases`, `regulus.identity.adapter` and
`regulus.claims.<extension>`. So a rule can write:

```yaml
when:
  claims:
    roles: credit-officer
    principal_type: HUMAN
    department: risk        # from regulus.claims.department
```

### Numeric conditions on tool arguments

For the `tool` phase, `/v1/check` accepts an optional `args` object holding the tool's
arguments (the ADK plugin sends the tool callback's arguments automatically). They are
available to rules as `args.<name>`; nested objects use dotted names, so
`{"order": {"total": 250}}` matches `args.order.total`. Only string, number and boolean
argument values are exposed.

| Operator | Meaning | Example |
|---|---|---|
| `gt` | strictly greater than | `args: { amount: { gt: 10000 } }` |
| `gte` | greater than or equal | `args: { amount: { gte: 10000 } }` |
| `lt` | strictly less than | `args: { amount: { lt: 100 } }` |
| `lte` | less than or equal | `args: { amount: { lte: 100 } }` |
| `between` | inclusive range `[lower, upper]` | `args: { score: { between: [0.0, 1.0] } }` |

Comparisons use `BigDecimal`, so `10000` equals `10000.00` and decimals are not rounded
through binary floating point. Several operators on one argument must all hold
(`{ gte: 10, lt: 100 }` means `10 <= x < 100`), and every entry under `args` must match.

```yaml
- id: confirm-large-payment
  clause: "internal payment controls"
  when:
    target:
      kind: tool
      id: payment
    args:
      amount: { gt: 10000 }
  then:
    effect: require_confirmation
    code: large_payment
    reason: Payments above 10000 need human confirmation.
```

Numeric conditions **fail closed**: when the rule's other conditions match but the
argument is missing or not a number, evaluation stops with a `block` whose code is
`numeric_condition_invalid` and whose reason names the argument (never its value),
rather than falling through to the default allow. A rule whose other conditions do not
match (for example a `target.kind: model` rule on a tool call, or a `currency: RUB`
condition next to the numeric one on a call in `EUR`) is not affected.

Argument values are never written to the audit log: they are passed only to policy
evaluation, not to `AuditTrail` details, and the fail-closed reason above deliberately
omits the offending value because refusal reasons are recorded as audit event messages.

## Outcomes and evaluation

`then.effect` is one of:

| Effect | Meaning | Required fields |
|---|---|---|
| `allow` | allow the call (optional explicit allow rule for audit clarity) | none |
| `block` | refuse the call; the model or tool is not invoked | `code`, `reason`, `clause` |
| `require_confirmation` | route the call through ADK's `ToolConfirmation` HITL flow (a refusal on a model call) | `code`, `reason`, `clause` |

`code` is a stable machine-readable identifier recorded in the audit trail; `reason` is the
human-readable explanation shown on refusal; `clause` is the regulation clause the decision
cites (on a rule, or `"${binding}"` on a shipped template). Prefer the `clause` on the rule
so every non-allow outcome cites regulation.

Rules are evaluated **in declaration order**; the **first matching rule decides**. If no rule
matches, the call is allowed by default (the evaluation reports `isDefaultAllow() == true`
and no rule id). Evaluation is pure: the same input always yields the same decision, which
makes a decision reproducible from its input.

## Built-in rules

The three mechanisms Regulus enforces out of the box are shipped as an ordinary policy set,
`policies/builtin-policy.yaml` in `regulus-ai-policy-language`, exposed as
`ShippedPolicies.template()`. Each rule has a `mechanism` and `clause: "${binding}"`. Binding
the template to a profile (`ShippedPolicies.bind(clauses, profileName)`):

- keeps only the rules whose mechanism the profile's `ControlBinding`s include;
- replaces `"${binding}"` with the bound `clause`;
- replaces `${clause}` and `${profile}` in the reason.

| Mechanism | Matches | Outcome |
|---|---|---|
| `purpose-binding` | `purpose` is absent or blank | `block`, code `missing_purpose`, clause from profile |
| `automated-decisions-safeguards` | `target.kind: model` and attribute `automated_legal_effect: "true"` | `require_confirmation`, code `art_22_safeguard` |
| `vulnerable-customer-handling` | attribute `vulnerable_customer: "true"` | `require_confirmation`, code `vulnerable_customer` |

`PolicyDecider.fromProfile(profile)` builds this binding once per profile and evaluates it on
each call; `DefaultPolicyEngine` delegates to the same engine. The effective behaviour for a
profile is therefore the shipped rules that its bindings keep, with that profile's clauses
and profile name.

## Using a policy set in an agent

```java
PolicySet policy = PolicySets.parse(Path.of("src/main/resources/policies/acme-policy.yaml"));

PolicyDecider decider = PolicyDecider.fromPolicySet(policy);
RegulusPolicyPlugin plugin = RegulusPolicyPlugin.withDecider(profile, decider);
App app = App.builder("my-agent", rootAgent).plugin(plugin).build();
```

Several files can be merged into one ordered set (rule ids must stay unique across them):

```java
PolicySet merged = PolicySets.merge(PolicySets.parseAll(Path.of("src/main/resources/policies")));
```

The evaluator returns `PolicyEvaluation` with `effect`, `ruleId`, `code`, `reason`, `clause`,
`policyId` and `policyVersion`, and the decider maps it to `PolicyDecision.Allow`,
`PolicyDecision.Block` or `PolicyDecision.RequireConfirmation` carrying the clause to
`ControlDecision` and the audit trail. For logic outside the format, keep a Java
`PolicyDecider` and delegate to `PolicyEvaluator.evaluate(policy, input)` from it.

## Testing rules offline

### `regulus policy test`

```bash
regulus policy test src/main/resources/policies src/test/resources/policy-fixtures.yaml
```

The first argument is a policy file or a directory (`*.yaml` / `*.yml`, recursive, merged in
path order). The second is a fixture file or directory of fixtures:

```yaml
fixtures:
  - name: blocks a non-UK credit decision
    input:
      tenant: acme-uk
      jurisdiction: UK
      purpose: CREDIT_DECISION
      target: { kind: tool, id: credit_decision }
      claims:
        roles: [credit-officer]
      attributes:
        channel: branch
    expect:
      effect: block
      rule: uk-credit-decision-only   # optional
      code: outside_uk_credit_policy  # optional
      clause: "UK GDPR Art. 5(1)(b)"  # optional
```

`expect.effect` is required; `rule`, `code` and `clause` are compared when present. The
command prints one `PASS` or `FAIL` line per fixture with the mismatched fields and a summary,
and exits `0` if every fixture passed, `1` if any failed and `2` if a policy, fixture or
argument could not be read or validated. See the [CLI reference](../reference/cli.md).

### Gradle build-time validation

Declare policy sources in the `regulusCompliance` block:

```kotlin
regulusCompliance {
    profiles = listOf("uk-gdpr", "fca-sysc")
    policySources = listOf("src/main/resources/policies")
}
```

`./gradlew regulusPolicyCompile` parses every file under each source (a file, or a directory
of `*.yaml` / `*.yml` files, recursive). A missing path, a directory with no policy files, or
any invalid document fails the build with the file and the problem. With no `policySources`
declared, the task does nothing.

## Limits and alternatives

The format is intentionally narrow: six match dimensions, three effects, no arithmetic or
free-form expressions. An unsupported case is handled in Java behind a `PolicyDecider` that
can still call `PolicyEvaluator` for the rules the format covers. Other policy engines (CEL,
Cedar, OPA/Rego, an external decision point) were evaluated and rejected in
ADR-014 (`docs/decisions/ADR-014-policy-language.md` in the repository).

- Format rules are enforced by `PolicySets`; a typo, unknown key or duplicate id is always an
  error, never ignored.
- Changing a policy file does not change a call's decision unless the file is reloaded; the
  `PolicySet` passed to `PolicyDecider.fromPolicySet` is fixed for the plugin's lifetime.
- `regulus.claims.<name>` attributes are read as comma-separated claim values; an extension
  value that contains a comma is split.

## See also

- [Policy plugin](../plugins/policy.md)
- [Custom policy guards](custom-policy-guards.md)
- [Gradle plugin tasks](../reference/gradle-plugin.md)
- [CLI reference](../reference/cli.md)
