# Source of the previous performance status

[Issue #310](https://github.com/esploro-group/regulus/issues/310) · 23 December 2026 · OpenAI Codex

Use the performance record on the model before applying the new measurement. Registration can supply a performance record without generating an alert. Looking up the last alert would miss that state and would also require reading the history on every call.

Use `UNKNOWN` for a missing prior status. A first healthy reading has no observed problem to recover from. Only a return to `NOMINAL` from `DEGRADED` or `CRITICAL` records a recovery. Store every measurement so that suppressing repeated alerts never discards newer metrics.
