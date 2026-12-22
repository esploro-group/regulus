# Validate null prompt arguments in the manager

- Date: 2026-12-22
- Agent: OpenAI Codex
- Context: [#296](https://github.com/esploro-group/regulus/issues/296) · [Session](../sessions/2026-12-22-1731-codex.md) · [Progress](../progress/mcp-prompt-null-arguments.md)

## Problem

A null map could throw during validation. A required key with a null value
could reach the handler.

## Options considered

Normalising the map in the controller would cover JSON-RPC but leave direct
callers exposed. The manager already validates required arguments for both.

## Decision and rationale

Use `Map.of()` for a null map after lookup and check required values with
`get`. An absent key and an explicit null need the same error.

## Consequences

Existing maps pass through unchanged, preserving optional values and defaults.
The empty map is immutable, so handlers that mutate inputs must copy it.

## Follow-up actions

No additional controller change is needed for this issue.
