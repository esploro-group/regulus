# Decision: Use the root locale at the A2A status conversions

**Date**: 2026-12-23
**Agent**: ChatGPT
**Context**: Issue #344, [session](../sessions/2026-12-23-1904-chatgpt.md)

## Problem

A2A status values are protocol strings, but the no-argument toLowerCase()
uses the JVM default locale. Three enum names contain I and convert to
non-ASCII strings in Turkish.

## Options Considered

1. Apply Locale.ROOT at the five controller call sites. Small, explicit
   change; directly matches the maintainer's instructions.
2. Add a shared helper to TaskState. Reduces duplication but adds another
   method to the enum and is not necessary for five straightforward calls.
3. Change the client parser. Would leave invalid protocol strings for other
   clients and would not fix the producer.

## Decision

Use option 1 and test the actual controller outputs rather than a helper.
Leave HttpA2aClient unchanged because it already uses Locale.ROOT.

## Consequences

No new API, dependencies or change to task lifecycle semantics. The proposed
tests also assert that the existing client parses each server status correctly.

## Follow-up

Run the A2A JUnit suite in a complete checkout before submission.
