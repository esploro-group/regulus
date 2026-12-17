"""``RegulusClient`` and the session-state mapping."""

from __future__ import annotations

from datetime import datetime, timezone

import httpx

from regulus_adk import Decision, RegulusClient
from regulus_adk import state as rs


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
    assert rs.read({rs.ATTRIBUTE_PREFIX + "a": True})["attributes"] == {"a": "True"}
