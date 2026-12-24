# Feature Progress: Locale-independent A2A task statuses

**Epic/Feature ID**: #344
**Owner**: Ayazdarjada
**Started**: 2026-12-23 (UTC)
**Status**: In Progress â€” local patch prepared, full suite pending

## Overview

Ensure the A2A server and streaming controllers produce stable ASCII task
status strings across locales.

## Success Criteria

- [x] All five conversion sites use Locale.ROOT.
- [x] Regression tests are written for all five states in Turkish locale.
- [x] Default locale is restored in the test teardown.
- [x] Round-trip test is written using the existing HttpA2aClient parser.
- [x] Unreleased changelog entry.
- [x] Isolated Java 21 expression checks pass (25/25).
- [x] Run the targeted A2A JUnit suite, including existing tests.
- [ ] Review and submit a PR after human approval.

## Sessions

| Date | Agent | Summary | Session Notes |
|---|---|---|---|
| 2026-12-23 | ChatGPT | Local patch and isolated verification | [Session](../sessions/2026-12-23-1904-chatgpt.md) |

## Decisions Made

Apply the five direct locale changes, as requested by the maintainer.
See [decision](../decisions/2026-12-23-a2a-status-locale.md).

## Testing Strategy

Run in a complete clone with JDK 21:

```sh
./gradlew :platform:starters:regulus-ai-agents-spring-boot-starter:test --tests 'group.esploro.regulus.agents.a2a.*'
```

No live HTTP server or external services are necessary for the new tests.

## Verified test results
- 32 tests passed, 0 failures, 0 errors, 0 skipped.
- BUILD SUCCESSFUL in 17m 34s.
