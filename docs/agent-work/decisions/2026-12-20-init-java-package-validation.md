# Validate Java package names at the CLI boundary

**Date**: 2026-12-20
**Agent**: OpenAI Codex
**Context**: [Issue #190](https://github.com/esploro-group/regulus/issues/190)

## Options considered

- Use the JDK's qualified-name check in `InitCommand`.
- Split the name into segments and check identifiers and keywords separately.
- Validate in the scaffolder, which would change behaviour for every caller.

## Decision

Use `SourceVersion.isName` with `RELEASE_21` in `InitCommand.call()` before
constructing the scaffold request. The generated project targets Java 21,
and the JDK already defines the identifier and keyword rules for that release.
An early return also protects existing project files when the CLI receives
`--force` with an invalid package.
