"""Optional Haystack confirmation strategy for Regulus tool checks."""

from __future__ import annotations

import asyncio
from typing import TYPE_CHECKING, Any

from .client import Decision, RegulusClient

if TYPE_CHECKING:
    from haystack.hooks.human_in_the_loop import ToolExecutionDecision


class RegulusConfirmationStrategy:
    """Ask the Regulus control plane before a Haystack Agent runs a tool.

    Only an explicit allow runs the original call. Use a dedicated client
    with either the synchronous strategy (as a context manager) or
    ``Agent.run_async()`` and the client's async context manager, not both.
    """

    def __init__(
        self,
        client: RegulusClient,
        *,
        tenant: str | None = None,
        app: str | None = None,
        agent: str | None = None,
    ) -> None:
        try:
            from haystack.hooks.human_in_the_loop import ToolExecutionDecision
        except ImportError as exc:
            raise ImportError(
                "RegulusConfirmationStrategy needs Haystack: install the haystack extra, "
                "e.g. pip install 'regulus-adk[haystack]'"
            ) from exc
        self.client = client
        self._decision_type = ToolExecutionDecision
        self._context = {
            key: value for key, value in (
                ("tenant_id", tenant), ("app_name", app), ("agent_name", agent)
            ) if value is not None
        }
        self._runner: asyncio.Runner | None = None
        self._used_async = False
        self._closed = False

    def _result(
        self, tool_name: str, tool_params: dict[str, Any], tool_call_id: str | None,
        decision: Decision,
    ) -> ToolExecutionDecision:
        execute = decision.allowed
        return self._decision_type(
            tool_name=tool_name,
            execute=execute,
            tool_call_id=tool_call_id,
            feedback=None if execute else (decision.reason or decision.refusal_message()),
            final_tool_params=tool_params if execute else None,
        )

    async def _check(
        self, tool_name: str, tool_params: dict[str, Any], tool_call_id: str | None,
    ) -> ToolExecutionDecision:
        try:
            decision = await self.client.check(
                "tool", dict(self._context), target=tool_name, args=tool_params,
            )
            if not isinstance(decision, Decision):
                decision = Decision.unreachable("invalid decision")
        except Exception as exc:
            # For example, HTTPX can reject non-JSON arguments before making a
            # request. Never approve when the check itself cannot complete.
            decision = Decision.unreachable(type(exc).__name__)
        return self._result(tool_name, tool_params, tool_call_id, decision)

    def run(
        self,
        *,
        tool_name: str,
        tool_description: str,
        tool_params: dict[str, Any],
        tool_call_id: str | None = None,
        confirmation_strategy_context: dict[str, Any] | None = None,
    ) -> ToolExecutionDecision:
        """Check synchronously on a reusable event loop for the async client."""
        try:
            asyncio.get_running_loop()
        except RuntimeError:
            in_async_loop = False
        else:
            in_async_loop = True
        if self._closed or self._used_async or in_async_loop:
            return self._result(
                tool_name, tool_params, tool_call_id,
                Decision.unreachable("use run_async with a dedicated async client"),
            )

        try:
            # asyncio.run() would close its loop after each call while HTTPX
            # may keep connections open. A Runner keeps one loop for all sync
            # calls; the context manager closes the client on the same loop.
            if self._runner is None:
                self._runner = asyncio.Runner()
            return self._runner.run(self._check(tool_name, tool_params, tool_call_id))
        except Exception as exc:
            return self._result(
                tool_name, tool_params, tool_call_id, Decision.unreachable(type(exc).__name__),
            )

    async def run_async(
        self,
        *,
        tool_name: str,
        tool_description: str,
        tool_params: dict[str, Any],
        tool_call_id: str | None = None,
        confirmation_strategy_context: dict[str, Any] | None = None,
    ) -> ToolExecutionDecision:
        """Check asynchronously using the caller's event loop."""
        if self._closed or self._runner is not None:
            return self._result(
                tool_name, tool_params, tool_call_id,
                Decision.unreachable("use a separate client for async calls"),
            )
        self._used_async = True
        return await self._check(tool_name, tool_params, tool_call_id)

    def close(self) -> None:
        """Close a synchronous strategy's client and its event loop."""
        if self._closed or self._used_async:
            return
        # Even an Agent run that requested no tools owns a dedicated client.
        if self._runner is None:
            self._runner = asyncio.Runner()
        try:
            self._runner.run(self.client.aclose())
        finally:
            self._runner.close()
            self._runner = None
            self._closed = True

    def __enter__(self) -> RegulusConfirmationStrategy:
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.close()
