# Clearing stale kill switches during refreshState

[Issue #312](https://github.com/esploro-group/regulus/issues/312) · 23 December 2026 · Gemini

When `stateProvider.loadAllStates()` succeeds, replace the in-memory view with the provider snapshot: set `globalState` to `externalStates.getOrDefault("global", KillSwitchState.inactive())`, retain only `scopedStates` keys present in `externalStates.keySet()`, and then put every non-global entry from the provider.

Keep the existing in-memory state untouched inside the `catch (Exception e)` block so a transient provider failure never disables an active kill switch.

Do not publish `KillSwitchEvent.deactivated(...)` during `refreshState()`. Remote activations during refresh do not currently publish `KillSwitchEvent.activated(...)` either, so keeping refresh silent preserves symmetry and keeps this bug fix minimal.
