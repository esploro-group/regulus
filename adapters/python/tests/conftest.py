"""Fixtures: a scripted model, a fake control plane and a real ADK ``InMemoryRunner``."""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, AsyncGenerator, Callable

import httpx
import pytest
from google.adk.agents import LlmAgent
from google.adk.apps import App
from google.adk.models.base_llm import BaseLlm
from google.adk.models.llm_request import LlmRequest
from google.adk.models.llm_response import LlmResponse
from google.adk.runners import InMemoryRunner
from google.genai import types

from regulus_adk import RegulusClient, RegulusPlugin
from regulus_adk import state as rs

APP = "bank"
USER = "u1"

OK_STATE = {
    rs.PURPOSE_CODE: "account-servicing",
    rs.REGION: "europe-west2",
    rs.TENANT_ID: "acme",
}


def text(t: str) -> LlmResponse:
    return LlmResponse(content=types.Content(role="model", parts=[types.Part(text=t)]))


def call_tool(name: str, args: dict[str, Any]) -> LlmResponse:
    return LlmResponse(content=types.Content(
        role="model", parts=[types.Part(function_call=types.FunctionCall(name=name, args=args))]))


class ScriptedLlm(BaseLlm):
    """Answers each model call with the next scripted response; records what it was sent."""

    script: list[LlmResponse] = []
    requests: list[LlmRequest] = []

    async def generate_content_async(
        self, llm_request: LlmRequest, stream: bool = False
    ) -> AsyncGenerator[LlmResponse, None]:
        self.requests.append(llm_request.model_copy(deep=True))
        yield self.script.pop(0) if self.script else text("done")

    def everything_sent(self) -> str:
        """All text and tool results the model was sent, across every request."""
        sent = []
        for r in self.requests:
            for c in r.contents:
                for p in c.parts or []:
                    if p.text:
                        sent.append(p.text)
                    if p.function_response is not None and p.function_response.response:
                        sent.append(json.dumps(p.function_response.response))
        return "\n".join(sent)


@dataclass
class Tools:
    balances: int = 0
    transfers: int = 0
    lookups: list[str] = field(default_factory=list)

    def get_balance(self) -> dict:
        """Returns the account balance."""
        self.balances += 1
        return {"balance": "1200 GBP"}

    def transfer_funds(self, amount: int) -> dict:
        """Transfers money."""
        self.transfers += 1
        return {"status": "sent", "amount": amount}

    def lookup_customer(self, customer_id: str) -> dict:
        """Returns a customer record."""
        self.lookups.append(customer_id)
        return {"nino": "AB123456C", "notes": ["mail jo@example.com"], "balance": 1200}


@dataclass
class FakeControlPlane:
    """Answers the control-plane API in memory. Override ``decide`` per test."""

    decide: Callable[[dict[str, Any]], dict[str, Any] | None] = lambda body: None
    checks: list[dict[str, Any]] = field(default_factory=list)
    events: list[dict[str, Any]] = field(default_factory=list)
    fail_audit: bool = False

    def handler(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content or b"{}")
        if request.url.path == "/v1/check":
            self.checks.append(body)
            sent = body.get("texts", [])
            texts = [t.replace("AB123456C", "<NINO_1>").replace("jo@example.com", "<EMAIL_1>") for t in sent]
            redactions = {name: n for name, raw in (("NINO", "AB123456C"), ("EMAIL", "jo@example.com"))
                          if (n := sum(t.count(raw) for t in sent))}
            answer = self.decide(body) or {"decision": "allow"}
            answer.setdefault("texts", texts if answer["decision"] == "allow" else body.get("texts", []))
            answer.setdefault("redactions", redactions)
            return httpx.Response(200, json=answer)
        if request.url.path == "/v1/audit/events":
            if self.fail_audit:
                return httpx.Response(503, json={"error": "unavailable", "message": "disk full"})
            self.events.append(body)
            return httpx.Response(200, json={"chain_index": len(self.events) - 1, "event_hash": "h"})
        return httpx.Response(404)

    def phases(self) -> list[str]:
        return [c["phase"] for c in self.checks]

    def operations(self) -> list[str]:
        return [e["operation"] for e in self.events]


def block(control: str, code: str, decision: str = "block") -> dict[str, Any]:
    return {
        "decision": decision,
        "control": control,
        "code": code,
        "reason": "test",
        "clause": "Test clause",
        "message": f"Regulus blocked this call ({control}: {code}). test [Test clause]",
    }


@dataclass
class Harness:
    llm: ScriptedLlm
    tools: Tools
    plane: FakeControlPlane
    runner: InMemoryRunner

    async def run(self, message: str, state: dict[str, Any] | None = None, session_id: str | None = None):
        if session_id is None:
            session = await self.runner.session_service.create_session(
                app_name=APP, user_id=USER, state=dict(OK_STATE if state is None else state))
            session_id = session.id
        events = []
        async for e in self.runner.run_async(
            user_id=USER, session_id=session_id,
            new_message=types.Content(role="user", parts=[types.Part(text=message)]),
        ):
            events.append(e)
        return events, session_id


def make_harness(script: list[LlmResponse], plane: FakeControlPlane | None = None,
                 transport: httpx.AsyncBaseTransport | None = None,
                 client: RegulusClient | None = None) -> Harness:
    plane = plane or FakeControlPlane()
    llm = ScriptedLlm(model="gemini-2.5-flash", script=list(script), requests=[])
    tools = Tools()
    agent = LlmAgent(name="assistant", model=llm, instruction="You are a bank assistant.",
                     tools=[tools.get_balance, tools.transfer_funds, tools.lookup_customer])
    client = client or RegulusClient("http://regulus.test",
                                     transport=transport or httpx.MockTransport(plane.handler))
    app = App(name=APP, root_agent=agent, plugins=[RegulusPlugin(client)])
    return Harness(llm, tools, plane, InMemoryRunner(app=app))


@pytest.fixture
def harness_factory():
    return make_harness


def final_text(events) -> str:
    return "".join(p.text for e in events if e.content for p in (e.content.parts or []) if p.text)


def tool_response(events, name: str) -> dict[str, Any] | None:
    for e in events:
        for r in e.get_function_responses():
            if r.name == name:
                return r.response
    return None
