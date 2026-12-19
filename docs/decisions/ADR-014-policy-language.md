# ADR-014: A small in-repo policy language for Regulus guards

- Status: Accepted
- Date: 2026-12-19
- Related: ADR-006 (ADK as the primary runtime), ADR-013 (local control plane)

## Context

Regulus applies a request's compliance profile to every model and tool call in
`RegulusPolicyPlugin` through `PolicyDecider`. Until now a caller could only use one of two
shapes:

1. `PolicyDecider.fromProfile(profile)`, which evaluates three hard-coded guards in
   `DefaultPolicyEngine` (purpose binding, Art. 22 automated-decision safeguards,
   vulnerable-customer handling) with branch logic per mechanism; or
2. a hand-written Java lambda (`context -> new PolicyDecision.Block(...)`).

That is a good runtime core, but it leaves no supported way for a firm to express *its own*
policy rules — for example "only the UK tenant may run `credit_decision` for
`CREDIT_DECISION`", or "service identities may not invoke this model" — without writing and
compiling Java. The repository also carried two empty DSL modules (`platform/dsl/regulus-ai-dsl-yaml`
and `platform/dsl/regulus-ai-dsl-kotlin`) that were listed in the build but implemented
nothing, and documentation that described them as if they worked.

## Decision

Adopt a small, strict, declarative **Regulus policy language** as the single policy authoring
format, implemented in-repo as a pure-Java module, and remove the empty DSL stubs.

- **Module.** New `platform/core/regulus-ai-policy-language` (Java 21, SnakeYAML only — no
  Spring, no ADK) holds the model (`PolicySet`, `PolicyRule`, `RuleMatch`, `ValueCondition`,
  `Effect`, `PolicyOutcome`, `PolicyInput`, `PolicyEvaluation`), the strict YAML reader
  `PolicySets`, the pure `PolicyEvaluator` and the shipped built-in rules
  (`ShippedPolicies`, `policies/builtin-policy.yaml`). It is exported through the BOM and
  `regulus-ai-adk-plugins`.
- **Document shape.** `apiVersion: regulus.esploro.io/v1`, `kind: PolicySet`,
  `metadata.{id, version, title}`, `spec.rules[]` with `id`, optional `description`,
  optional `mechanism`, optional `clause`, optional `when`, required `then`.
- **Matching.** A rule's `when` may constrain `tenant`, `jurisdiction`, `purpose`, `target`
  (`kind`, `id`), `claims` and `attributes`. A condition is one value, a list of values (any of
  them present) or `{absent: true}` (missing or blank). Conditions in a rule are ANDed; rules
  are tried in order and the first match decides; no match allows the call.
- **Outcomes.** `effect: allow | block | require_confirmation`, with `code` and `reason`
  required for anything other than `allow`, and `clause` required for `block` and
  `require_confirmation` so every non-allow decision cites a regulation clause.
- **Shipped guards as data.** The three built-in mechanisms are an ordinary policy set bound
  to the active profile: `clause: "${binding}"` resolves to the profile's `ControlBinding`
  clause and rules whose mechanism the profile does not bind are dropped.
  `DefaultPolicyEngine` becomes a thin binding step over `ShippedPolicies.bind(...)`.
- **Integration.** `PolicyDecider.fromPolicySet(PolicySet)` evaluates any set against a
  `PolicyContext`; `PolicyDecision.RequireConfirmation` carries the cited clause to
  `ControlDecision`, matching `Block`. `PolicyContextBridge` exposes `regulus.principal_type`
  and `regulus.claims.<name>` so rules can match identity claims.
- **Offline tooling.** `regulus policy test <rules> <fixtures>` evaluates rules against
  fixture cases (exit 0 all pass, 1 any fail, 2 parse/usage error); the Gradle task
  `regulusPolicyCompile` validates every declared `policySources` path and fails naming the
  file and problem.
- **Removals.** `platform/dsl/regulus-ai-dsl-yaml` and `platform/dsl/regulus-ai-dsl-kotlin`
  are deleted; `documentation/docs/advanced/dsl-configuration.md` is replaced by
  `advanced/policy-language.md`.

The reader is strict on purpose: unknown keys, duplicate YAML keys, duplicate rule ids,
missing required fields and misplaced placeholders fail with the location in the message.
A typo must fail the build, not silently weaken a guard.

## Alternatives Considered

- **Embed CEL (Common Expression Language).** Expressive and familiar, but adds a parser,
  type-checker and evaluator dependency, allows arbitrary expressions that are harder to audit
  and need extra work to require clause citations; overkill for the dimensions Regulus needs
  (a small closed set of call fields).
- **Embed Cedar or OPA/Rego.** Mature policy engines with external runtimes and their own
  authoring tooling. They would make Regulus policies look different from the rest of the
  YAML-first platform, add heavy runtimes to the pure-ADK plugin, and their semantics
  (permit/forbid with evaluation rules) do not map directly to Regulus' three outcomes
  (allow, block, confirmation) and clause citations.
- **Call an external policy decision point (e.g. OPA sidecar).** Adds a network dependency to
  every model and tool call and a new failure mode; ADR-013 already positions the local
  control plane as the network boundary, and policy evaluation must stay in-process and pure.
- **Keep bespoke Java `PolicyDecider` lambdas only.** The status quo: requires compilation for
  every rule change, cannot be validated offline, and leaves the built-in guards as branching
  code rather than auditable artifacts.
- **Keep the Kotlin/YAML pipeline DSL stubs and grow them into a full agent DSL.** Those
  modules duplicated ADK's own agent definition (`App`, `LlmAgent`, tools) without adding
  compliance behaviour; maintaining a parallel agent DSL is out of scope. Agent structure stays
  with ADK; Regulus owns the policy layer.

## Consequences

- Policy rules are data: versioned in the repository, cited in audit records by rule id,
  policy id and version, and testable offline without an ADK runtime.
- Adding a guard is editing YAML plus a fixture, not editing `DefaultPolicyEngine`.
- The schema is deliberately narrow (six match dimensions, three effects); a request that
  needs logic outside them still uses a Java `PolicyDecider` that can delegate to a
  `PolicySet`.
- The format is Regulus-specific; a firm standardising on Cedar/OPA can still translate a
  `PolicySet` into a `PolicyDecider` rather than adopting the YAML format.
- Existing profile behaviour is unchanged: the shipped rules reproduce the three guard
  decisions, their codes, messages and clause citations.
- The reading of `regulus.*` attributes in `PolicyContextBridge` and `PolicyContexts` must
  stay in sync; this is covered by tests on both sides.

## References

- Policy language guide: `documentation/docs/advanced/policy-language.md`
- Policy plugin: `documentation/docs/plugins/policy.md`
- CLI reference: `documentation/docs/reference/cli.md`
- Gradle plugin reference: `documentation/docs/reference/gradle-plugin.md`
- Issue: esploro-group/regulus#37
