"""ADK session-state keys Regulus reads. The same names as the Java ``RegulusState``."""

from __future__ import annotations

import math
from datetime import datetime
from decimal import Decimal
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

# Java's Double.toString uses plain decimals inside 1e-3 <= |x| < 1e7, scientific outside.
_PLAIN_MIN = Decimal("1e-3")
_PLAIN_MAX = Decimal("1e7")


def _string(value: Any) -> str | None:
    if value is None:
        return None
    s = str(value)
    return None if not s.strip() else s


def _java_double(value: float) -> str:
    """Formats a float like Java 21's ``Double.toString``, so both adapters send the same text.

    Java 21 (since JDK 19) and Python's ``repr`` both use the shortest round-tripping
    digits, so only the spelling differs: ``NaN``/``Infinity``, a capital ``E`` with no
    ``+`` or leading zeros, at least one decimal digit, and Java's plain/scientific
    threshold.
    """
    if math.isnan(value):
        return "NaN"
    if math.isinf(value):
        return "Infinity" if value > 0 else "-Infinity"
    if value == 0:
        return "-0.0" if math.copysign(1.0, value) < 0 else "0.0"
    d = Decimal(repr(value))
    if _PLAIN_MIN <= abs(d) < _PLAIN_MAX:
        plain = format(d, "f")
        return plain if "." in plain else plain + ".0"
    mantissa, exponent = format(d.normalize(), "E").split("E")
    if "." not in mantissa:
        mantissa += ".0"
    return f"{mantissa}E{int(exponent)}"


def _attribute(value: Any) -> str | None:
    """Converts a policy attribute the way Java does.

    Booleans become ``true``/``false``; floats follow Java 21's ``Double.toString``
    (``NaN``, ``Infinity``, capital ``E``, scientific notation outside
    ``1e-3 <= |x| < 1e7``), matching Java 21's shortest round-tripping digits;
    blank strings are dropped.
    """
    if isinstance(value, bool):  # before anything else: bool is a subclass of int
        return "true" if value else "false"
    if isinstance(value, float):
        return _java_double(value)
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
        if value is not None and key[len(ATTRIBUTE_PREFIX):].strip()
    }
    if attributes:
        ctx["attributes"] = attributes
    return {k: v for k, v in ctx.items() if v is not None}
