"""ADK session-state keys Regulus reads. The same names as the Java ``RegulusState``."""

from __future__ import annotations

from datetime import datetime
from typing import Any, Mapping

PURPOSE_CODE = "regulus.purpose_code"
"""Purpose of processing for the call, checked by ``purpose-binding`` profiles."""
SUBJECT_ID = "regulus.subject_id"
"""The data subject the call is about."""
TENANT_ID = "regulus.tenant_id"
"""Tenant id; also a kill-switch scope (``tenant:<id>``)."""
REGION = "regulus.region"
"""Region the call is processed in, checked by data residency."""
IDENTITY_EXPIRES_AT = "regulus.identity.expires_at"
"""ISO-8601 expiry of the caller's token, checked by the identity-expiry control."""
ATTRIBUTE_PREFIX = "regulus.attr."
"""Prefix for policy attributes: ``regulus.attr.vulnerable_customer`` becomes ``vulnerable_customer``."""

EPOCH = "1970-01-01T00:00:00Z"


def _string(value: Any) -> str | None:
    if value is None:
        return None
    s = str(value)
    return None if not s.strip() else s


def _attribute(value: Any) -> str | None:
    """Converts a policy attribute the way Java does: booleans as ``true``/``false``, blanks dropped."""
    if isinstance(value, bool):  # before anything else: bool is a subclass of int
        return "true" if value else "false"
    return _string(value)


def _instant(value: Any) -> str | None:
    if isinstance(value, datetime):
        if value.tzinfo is None:
            return EPOCH  # a naive time is ambiguous: fail closed
        return value.isoformat()
    s = _string(value)
    if s is None:
        return None
    try:
        parsed = datetime.fromisoformat(s.replace("Z", "+00:00"))
    except ValueError:
        return EPOCH  # an unparseable expiry is treated as already expired
    if parsed.tzinfo is None:
        return EPOCH
    return parsed.isoformat()


def read(state: Mapping[str, Any] | None) -> dict[str, Any]:
    """Reads the Regulus keys from session state into the ``CallContext`` fields of the API."""
    if not state:
        return {}
    ctx: dict[str, Any] = {
        "purpose_code": _string(state.get(PURPOSE_CODE)),
        "subject_id": _string(state.get(SUBJECT_ID)),
        "tenant_id": _string(state.get(TENANT_ID)),
        "region": _string(state.get(REGION)),
        "identity_expires_at": _instant(state.get(IDENTITY_EXPIRES_AT)),
    }
    attributes = {
        key[len(ATTRIBUTE_PREFIX):]: value
        for key, value in (
            (key, _attribute(raw)) for key, raw in state.items() if key.startswith(ATTRIBUTE_PREFIX)
        )
        if value is not None
    }
    if attributes:
        ctx["attributes"] = attributes
    return {k: v for k, v in ctx.items() if v is not None}
