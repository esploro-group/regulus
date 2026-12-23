# Kill switch refresh state sync · #312

- [x] Update `KillSwitchManager.refreshState()` to clear missing global and scoped entries after `loadAllStates()` succeeds.
- [x] Preserve active in-memory state when `loadAllStates()` throws.
- [x] Add `StateRefresh` unit tests covering two-manager deactivation, retaining remaining active scoped switches, and provider errors.
- [x] Run `:platform:core:regulus-ai-kill-switch:test --rerun-tasks` on JDK 21 and update `CHANGELOG.md`.

[Session](../sessions/2026-12-23-0934-gemini.md) · [Decision](../decisions/kill-switch-refresh-state.md)
