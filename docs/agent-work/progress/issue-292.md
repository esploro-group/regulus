# LlmRouter ROUND_ROBIN counter overflow (#292)

Status: PR #299 open — https://github.com/esploro-group/regulus/pull/299 (CI run held for maintainer approval: `action_required`; review pending).

The implementation and tests are in the [Mistral Vibe session](../sessions/2026-12-22-1709-mistral-vibe.md).
The rationale for `Math.floorMod` and the package-private test hook is in
[the decision record](../decisions/round-robin-counter-wrap.md).

- [x] Regression test reproduces the `ArrayIndexOutOfBoundsException` on unfixed code
- [x] Fix applied (`Math.floorMod` on the starting index)
- [x] `CHANGELOG.md` entry under Unreleased → Fixed
- [x] Module tests pass with the fix (9/9, fresh `--rerun-tasks` execution)
- [x] Branch synced with upstream main (`b3a15d7`); CHANGELOG conflict resolved keeping all entries
- [x] Full build run with Docker available: all Docker-dependent tests pass; only pre-existing environmental `adk-plugins` failures remain (proven on pristine upstream baseline)
- [x] PR opened: #299 — https://github.com/esploro-group/regulus/pull/299
- [x] Rebased onto upstream main (`42cac9b`) to resolve the PR #299 merge conflict; CHANGELOG conflict resolved keeping all entries (own #292 entry at top of Unreleased → Fixed)
