"""ADK session-state keys Regulus reads. The same names as the Java ``RegulusState``."""

from __future__ import annotations

import logging
import math
import re
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Any, Mapping

log = logging.getLogger("regulus_adk")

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

# fromisoformat also accepts compact dates, arbitrary separators and missing seconds.
# Keep the fraction separate so Python's microsecond precision cannot truncate nanoseconds.
_INSTANT = re.compile(
    r"(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.(\d{0,9}))?"
    r"(Z|[+-]\d{2}:[0-5]\d(?::[0-5]\d)?)",
    re.ASCII | re.IGNORECASE,
)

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


def _scalar(value: Any) -> str | None:
    """Converts a scalar value to its Java ``toString()`` spelling, or ``None`` if blank."""
    if value is None:
        return None
    if isinstance(value, bool):  # before anything else: bool is a subclass of int
        return "true" if value else "false"
    if isinstance(value, float):
        return _java_double(value)
    return _string(value)


def _attribute(value: Any, key: str) -> str | None:
    """Converts a policy attribute the way Java does.

    Booleans become ``true``/``false``; floats follow Java 21's ``Double.toString``
    (``NaN``, ``Infinity``, capital ``E``, scientific notation outside
    ``1e-3 <= |x| < 1e7``), matching Java 21's shortest round-tripping digits;
    blank strings are dropped. Non-scalar values are dropped with a warning so
    Python and Java never send different string spellings.
    """
    if value is None:
        return None
    if isinstance(value, (bool, float, str, int, Decimal)):
        return _scalar(value)
    log.warning("Dropping non-scalar policy attribute '%s' of type %s", key, type(value).__name__)
    return None


def _instant(value: Any) -> str | None:
    """Send an expiry in UTC, treating malformed or ambiguous values as already expired."""
    try:
        if isinstance(value, datetime):
            if value.utcoffset() is None:
                return EPOCH
            utc = value.astimezone(UTC)
            fraction = f"{utc.microsecond:06d}"
        else:
            s = _string(value)
            if s is None:
                return None
            match = _INSTANT.fullmatch(s)
            if not match:
                return EPOCH
            date, time, fraction, zone = match.groups(default="")
            # Instant.parse maps 24:00:00 to the start of the following day
            # and a leap second to the preceding second.
            next_day = time == "24:00:00" and not fraction.strip("0")
            if next_day:
                time = "00:00:00"
            elif time == "23:59:60":
                time = "23:59:59"
            parsed = datetime.fromisoformat(f"{date}T{time}{zone.upper()}")
            offset = parsed.utcoffset()
            if offset is None or abs(offset) > timedelta(hours=18):  # java.time.ZoneOffset limit
                return EPOCH
            if next_day:
                parsed += timedelta(days=1)
            utc = parsed.astimezone(UTC)
    except (ValueError, OverflowError):
        return EPOCH

    # Instant.toString emits zero, three, six or nine fractional digits.
    stamp = utc.replace(tzinfo=None).isoformat(timespec="seconds")
    fraction = fraction.ljust(9, "0")
    while fraction.endswith("000"):
        fraction = fraction[:-3]
    return f"{stamp}.{fraction}Z" if fraction else f"{stamp}Z"


def read(state: Mapping[str, Any] | None) -> dict[str, Any]:
    """Reads the Regulus keys from session state into the ``CallContext`` fields of the API."""
    if not state:
        return {}
    ctx: dict[str, Any] = {
        "purpose_code": _scalar(state.get(PURPOSE_CODE)),
        "subject_id": _scalar(state.get(SUBJECT_ID)),
        "tenant_id": _scalar(state.get(TENANT_ID)),
        "region": _scalar(state.get(REGION)),
        "identity_expires_at": _instant(state.get(IDENTITY_EXPIRES_AT)),
    }
    attributes: dict[str, str] = {}
    for key, raw in state.items():
        if not key.startswith(ATTRIBUTE_PREFIX):
            continue
        name = key[len(ATTRIBUTE_PREFIX):]
        if not name.strip():
            continue
        value = _attribute(raw, name)
        if value is not None:
            attributes[name] = value
    if attributes:
        ctx["attributes"] = attributes
    return {k: v for k, v in ctx.items() if v is not None}
