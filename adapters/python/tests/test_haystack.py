"""Offline tests of the optional Haystack confirmation strategy."""

from __future__ import annotations

import asyncio
import json
import subprocess
import sys
from typing import Any

import httpx
import pytest

from regulus_adk import RegulusClient
from regulus_adk.haystack import RegulusConfirmationStrategy

CALL = {
    "tool_name": "record_entry",
    "tool_description": "Record an entry.",
    "tool_params": {"amount": 12},
    "tool_call_id": "call-1",
}
CONTEXT = {"tenant_id": "acme", "app_name": "ledger", "agent_name": "assistant"}


def test_base_import_without_haystack() -> None:
    # A client-only install still works, including importing the strategy
    # module; construction explains the optional dependency.
    script = """
import sys
import httpx
sys.modules["haystack"] = None
from regulus_adk import RegulusClient
from regulus_adk.haystack import RegulusConfirmationStrategy
try:
    RegulusConfirmationStrategy(RegulusClient(
        "http://regulus.test", transport=httpx.MockTransport(lambda request: None)
    ))
except ImportError as exc:
    assert "regulus-adk[haystack]" in str(exc), exc
else:
    raise AssertionError("Haystack should be optional")
"""
    result = subprocess.run(
        [sys.executable, "-c", script], capture_output=True, text=True, timeout=30
    )
    assert result.returncode == 0, result.stderr


@pytest.fixture
def mock_server():
    pytest.importorskip("haystack")
    checks: list[dict[str, Any]] = []
    loops: list[asyncio.AbstractEventLoop] = []
    response: dict[str, Any] = {"decision": "allow"}
    status = 200
    failure: bool = False

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "POST"
        assert request.url.path == "/v1/check"
        checks.append(json.loads(request.content))
        loops.append(asyncio.get_running_loop())
        if failure:
            raise httpx.ConnectError("unreachable", request=request)
        return httpx.Response(status, json=response)

    client = RegulusClient("http://regulus.test", transport=httpx.MockTransport(handler))
    strategy = RegulusConfirmationStrategy(client, tenant="acme", app="ledger", agent="assistant")

    def configure(
        decision: dict[str, Any], *, http_status: int = 200, unreachable: bool = False
    ) -> None:
        nonlocal response, status, failure
        response, status, failure = decision, http_status, unreachable

    return client, strategy, checks, loops, configure


def assert_checked(check):
    assert check == {
        "phase": "tool",
        "context": CONTEXT,
        "target": CALL["tool_name"],
        "args": CALL["tool_params"],
    }


def assert_allowed(result):
    assert result.execute is True
    assert result.tool_name == CALL["tool_name"]
    assert result.tool_call_id == CALL["tool_call_id"]
    assert result.final_tool_params == CALL["tool_params"]
    assert result.feedback is None


def assert_blocked(result, feedback):
    assert result.execute is False
    assert result.tool_name == CALL["tool_name"]
    assert result.tool_call_id == CALL["tool_call_id"]
    assert result.final_tool_params is None
    assert feedback in result.feedback


def test_sync_allow_and_repeated_checks_share_loop(mock_server):
    _, strategy, checks, loops, _ = mock_server
    with strategy:
        assert_allowed(strategy.run(**CALL))
        assert_allowed(strategy.run(**CALL))
    assert len(checks) == 2
    for check in checks:
        assert_checked(check)
    assert loops[0] is loops[1]
    assert loops[0].is_closed()
    assert_blocked(strategy.run(**CALL), "failing closed")


def test_sync_context_manager_closes_unused_client(mock_server):
    client, strategy, checks, _, _ = mock_server
    with strategy:
        pass
    assert client._http.is_closed
    assert_blocked(strategy.run(**CALL), "failing closed")
    assert checks == []


async def test_omits_unset_context_and_preserves_missing_id(mock_server):
    client, _, checks, _, _ = mock_server
    strategy = RegulusConfirmationStrategy(client)
    async with client:
        result = await strategy.run_async(**dict(CALL, tool_call_id=None))
    assert result.execute is True
    assert result.tool_call_id is None
    assert checks[0]["context"] == {}


async def test_async_allow_and_preserves_call(mock_server):
    client, strategy, checks, loops, _ = mock_server
    async with client:
        assert_allowed(await strategy.run_async(**CALL))
        assert loops == [asyncio.get_running_loop()]
    assert_checked(checks[0])


@pytest.mark.parametrize(
    ("decision", "feedback"),
    [
        ({"decision": "block", "reason": "Not permitted"}, "Not permitted"),
        ({"decision": "halt", "reason": "Kill switch is active"}, "Kill switch is active"),
        (
            {"decision": "require_confirmation", "reason": "Approval required"},
            "Approval required",
        ),
        ({"decision": "block"}, "Regulus blocked"),
        ({"decision": "unknown"}, "failing closed"),
    ],
)
async def test_async_refuses_every_non_allow(mock_server, decision, feedback):
    client, strategy, _, _, configure = mock_server
    configure(decision)
    async with client:
        assert_blocked(await strategy.run_async(**CALL), feedback)


@pytest.mark.parametrize("unreachable", [True, False])
def test_sync_refuses_unreachable_server(mock_server, unreachable):
    _, strategy, _, _, configure = mock_server
    configure({}, unreachable=unreachable, http_status=503)
    with strategy:
        assert_blocked(strategy.run(**CALL), "failing closed")


async def test_non_json_arguments_fail_closed(mock_server):
    client, strategy, checks, _, _ = mock_server
    async with client:
        call = dict(CALL, tool_params={"amount": object()})
        assert_blocked(await strategy.run_async(**call), "failing closed")
    assert checks == []


async def test_sync_call_from_running_loop_blocks(mock_server):
    client, strategy, checks, _, _ = mock_server
    async with client:
        assert_blocked(strategy.run(**CALL), "use run_async")
    assert checks == []


def _scripted_agent(mock_server, allowed):
    from haystack import component
    from haystack.components.agents import Agent
    from haystack.dataclasses import ChatMessage, ToolCall
    from haystack.hooks.human_in_the_loop import ConfirmationHook
    from haystack.tools import tool

    _, strategy, checks, _, configure = mock_server
    configure({"decision": "allow"} if allowed else {
        "decision": "block", "reason": "Not permitted",
    })
    calls = []

    @tool
    def record_entry(amount: int) -> str:
        """Record the amount."""
        calls.append(amount)
        return f"Recorded {amount}"

    @component
    class ScriptedChatGenerator:
        @component.output_types(replies=list[ChatMessage])
        def run(self, messages: list[ChatMessage], tools=None):
            if messages[-1].is_from("user"):
                call = ToolCall(
                    tool_name=CALL["tool_name"], arguments=CALL["tool_params"],
                    id=CALL["tool_call_id"],
                )
                return {"replies": [ChatMessage.from_assistant(tool_calls=[call])]}
            return {"replies": [ChatMessage.from_assistant("Done.")]}

        @component.output_types(replies=list[ChatMessage])
        async def run_async(self, messages: list[ChatMessage], tools=None):
            return self.run(messages, tools)

    agent = Agent(
        chat_generator=ScriptedChatGenerator(),
        tools=[record_entry],
        hooks={"before_tool": [ConfirmationHook(confirmation_strategies={"*": strategy})]},
    )
    return agent, [ChatMessage.from_user("Record an entry.")], calls, checks


def assert_agent_result(result, calls, checks, allowed):
    assert calls == ([12] if allowed else [])
    assert len(checks) == 1
    assert_checked(checks[0])
    expected = "Recorded 12" if allowed else "Not permitted"
    assert expected in [
        message.tool_call_result.result
        for message in result["messages"]
        if message.tool_call_result
    ]



@pytest.mark.parametrize("allowed", [True, False])
def test_sync_agent_never_runs_blocked_tool(mock_server, allowed):
    _, strategy, _, _, _ = mock_server
    agent, messages, calls, checks = _scripted_agent(mock_server, allowed)
    with strategy:
        result = agent.run(messages=messages)
    assert_agent_result(result, calls, checks, allowed)


@pytest.mark.parametrize("allowed", [True, False])
async def test_async_agent_never_runs_blocked_tool(mock_server, allowed):
    client, _, _, _, _ = mock_server
    agent, messages, calls, checks = _scripted_agent(mock_server, allowed)
    async with client:
        result = await agent.run_async(messages=messages)
    assert_agent_result(result, calls, checks, allowed)
