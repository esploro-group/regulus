"""``RegulusClient`` and the session-state mapping."""

from __future__ import annotations

import json
from datetime import datetime, timezone

import httpx
import pytest

from regulus_adk import Decision, RegulusClient, RegulusUnavailableError
from regulus_adk import state as rs


def test_timeout_reads_the_environment(monkeypatch):
    monkeypatch.setenv("REGULUS_SERVER_TIMEOUT", "0.5")
    client = RegulusClient("http://x")
    assert client.timeout == 0.5
    assert client._http.timeout.read == 0.5


def test_explicit_timeout_wins_over_the_environment(monkeypatch):
    monkeypatch.setenv("REGULUS_SERVER_TIMEOUT", "0.5")
    client = RegulusClient("http://x", timeout=9.0)
    assert client.timeout == 9.0


def test_timeout_defaults_to_five_seconds(monkeypatch):
    monkeypatch.delenv("REGULUS_SERVER_TIMEOUT", raising=False)
    assert RegulusClient("http://x").timeout == 5.0


@pytest.mark.parametrize("bad", ["abc", "0", "-1", "nan", "inf"])
def test_invalid_timeout_is_an_error(monkeypatch, bad):
    monkeypatch.setenv("REGULUS_SERVER_TIMEOUT", bad)
    with pytest.raises(ValueError, match="REGULUS_SERVER_TIMEOUT"):
        RegulusClient("http://x")


async def test_async_with_closes_the_client():
    async with RegulusClient("http://x") as client:
        assert not client._http.is_closed
    assert client._http.is_closed


async def test_check_sends_the_api_shape_and_the_token():
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["auth"] = request.headers.get("authorization")
        seen["body"] = request.read()
        return httpx.Response(200, json={"decision": "allow", "texts": ["<EMAIL_1>"], "redactions": {"EMAIL": 1}})

    client = RegulusClient("http://x", token="t", transport=httpx.MockTransport(handler))
    d = await client.check("model", {"tenant_id": "acme"}, target="m", texts=["a@b.com"])
    assert d.allowed and d.texts == ["<EMAIL_1>"] and d.redactions == {"EMAIL": 1}
    assert seen["auth"] == "Bearer t"
    assert b'"phase":"model"' in seen["body"].replace(b" ", b"")


@pytest.mark.parametrize("extra", [
    {},
    {"resource": "model-a", "message": "completed", "details": {"tokens": 7}},
])
async def test_record_sends_the_audit_event(extra):
    context = {"tenant_id": "acme"}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.method == "POST"
        assert request.url.path == "/v1/audit/events"
        assert json.loads(request.content) == {
            "context": context, "type": "model", "operation": "model.call", "outcome": "success", **extra,
        }
        return httpx.Response(200, json={"event_id": "evt-1"})

    async with RegulusClient("http://x", transport=httpx.MockTransport(handler)) as client:
        event = await client.record(context, type="model", operation="model.call", **extra)
    assert event == {"event_id": "evt-1"}


async def test_record_reports_the_operation_and_status_on_server_error():
    transport = httpx.MockTransport(lambda request: httpx.Response(500))
    async with RegulusClient("http://x", transport=transport) as client:
        with pytest.raises(RegulusUnavailableError) as exc:
            await client.record({}, type="model", operation="model.call")
    assert "model.call" in str(exc.value)
    assert "500" in str(exc.value)


async def test_record_preserves_the_original_transport_error():
    error = httpx.ConnectError("unreachable")

    def handler(request: httpx.Request) -> httpx.Response:
        raise error

    async with RegulusClient("http://x", transport=httpx.MockTransport(handler)) as client:
        with pytest.raises(RegulusUnavailableError) as exc:
            await client.record({}, type="model", operation="model.call")
    assert exc.value.__cause__ is error


async def test_a_short_texts_answer_is_not_trusted():
    client = RegulusClient("http://x", transport=httpx.MockTransport(
        lambda r: httpx.Response(200, json={"decision": "allow", "texts": []})))
    d = await client.check("model", {}, texts=["NINO AB123456C"])
    assert not d.allowed and d.code == "control_plane_unreachable"


async def test_garbage_is_a_block():
    client = RegulusClient("http://x", transport=httpx.MockTransport(lambda r: httpx.Response(200, text="<html>")))
    assert (await client.check("run", {})).code == "control_plane_unreachable"


def test_refusals_have_the_java_tool_result_shape():
    d = Decision("block", "regulus-policy", "tool_denied", "no mandate", "FCA SYSC 6.1.1R", "Regulus blocked this call")
    assert d.as_tool_result() == {
        "error": "Regulus blocked this call",
        "regulus": {"decision": "block", "control": "regulus-policy", "code": "tool_denied",
                    "reason": "no mandate", "clause": "FCA SYSC 6.1.1R"},
    }


def test_state_mapping():
    assert rs.read(None) == {}
    assert rs.read({rs.PURPOSE_CODE: "  ", rs.REGION: "europe-west2"}) == {"region": "europe-west2"}
    assert rs.read({rs.IDENTITY_EXPIRES_AT: "2030-01-01T00:00:00Z"})["identity_expires_at"] == "2030-01-01T00:00:00+00:00"
    assert rs.read({rs.IDENTITY_EXPIRES_AT: "2030-01-01T00:00:00"})["identity_expires_at"] == rs.EPOCH
    assert rs.read({rs.IDENTITY_EXPIRES_AT: datetime(2030, 1, 1, tzinfo=timezone.utc)})["identity_expires_at"].startswith("2030")
    assert rs.read({rs.ATTRIBUTE_PREFIX + "a": True})["attributes"] == {"a": "true"}
    assert rs.read({rs.ATTRIBUTE_PREFIX + "a": False})["attributes"] == {"a": "false"}
    assert rs.read({rs.ATTRIBUTE_PREFIX + "a": 1})["attributes"] == {"a": "1"}
    assert "attributes" not in rs.read({rs.ATTRIBUTE_PREFIX + "a": "  ", rs.ATTRIBUTE_PREFIX + "b": None})
