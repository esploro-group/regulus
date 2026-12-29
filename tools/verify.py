#!/usr/bin/env python3
"""Reference verifier for the Regulus audit chain (standard library only).

    python tools/verify.py audit.jsonl

Reads one sealed audit event per line (the format regulus-server writes with --audit-file and
`regulus audit verify` reads), rebuilds the canonical bytes of each event as written down in
documentation/docs/reference/audit-chain.md, and checks the hash chain.

Exit codes follow `regulus audit verify`: 0 verified, 1 tampered, 2 usage, parse or I/O error
(an empty file is an error, never a pass).
"""
import collections
import datetime
import hashlib
import json
import math
import re
import sys
from decimal import Decimal
from pathlib import Path

GENESIS_HASH = "0" * 64

# The event's fields, in the order the canonical form writes them.
FIELDS = ("eventId", "type", "timestamp", "correlationId", "userId", "agentId", "operation",
          "resource", "outcome", "message", "details", "metadata")

SEALED_FIELDS = {"event", "chainId", "chainIndex", "previousEventHash", "eventHash", "signature", "keyId"}

Sealed = collections.namedtuple("Sealed", "chain_id chain_index previous_hash event_hash canonical")

_SHORT_ESCAPES = {'"': '\\"', "\\": "\\\\", "\b": "\\b", "\t": "\\t", "\n": "\\n", "\f": "\\f", "\r": "\\r"}
_INSTANT = re.compile(r"^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?Z$")


class VerifyError(Exception):
    """The input cannot be read as an audit chain (exit code 2)."""


def sorted_keys(mapping):
    """Keys in ascending order of their UTF-16 code units, as the canonical form requires."""
    return sorted(mapping, key=lambda key: key.encode("utf-16-be", "surrogatepass"))


def java_double(value):
    """A float written the way Java's Double.toString writes it (100.0, 1.0E21, 1.0E-7, -0.0)."""
    if math.isnan(value) or math.isinf(value):
        raise ValueError("%r cannot be written in JSON" % value)
    if value == 0:
        return "-0.0" if math.copysign(1.0, value) < 0 else "0.0"
    sign = "-" if value < 0 else ""
    parts = Decimal(repr(abs(value))).as_tuple()
    digits = "".join(str(d) for d in parts.digits)
    exponent = parts.exponent
    stripped = digits.rstrip("0")
    exponent += len(digits) - len(stripped)
    digits = stripped
    scientific = exponent + len(digits) - 1  # position of the first digit
    if -3 <= scientific < 7:
        if scientific >= 0:
            whole = digits[:scientific + 1].ljust(scientific + 1, "0")
            fraction = digits[scientific + 1:] or "0"
            return "%s%s.%s" % (sign, whole, fraction)
        return "%s0.%s%s" % (sign, "0" * (-scientific - 1), digits)
    return "%s%s.%sE%d" % (sign, digits[0], digits[1:] or "0", scientific)


def _encode_string(text):
    out = ['"']
    for ch in text:
        code = ord(ch)
        if ch in _SHORT_ESCAPES:
            out.append(_SHORT_ESCAPES[ch])
        elif code < 0x20:
            out.append("\\u%04X" % code)
        elif 0xD800 <= code <= 0xDFFF:
            raise ValueError("a lone surrogate cannot be written")
        elif code > 0xFFFF:
            offset = code - 0x10000
            out.append("\\u%04X\\u%04X" % (0xD800 + (offset >> 10), 0xDC00 + (offset & 0x3FF)))
        else:
            out.append(ch)
    out.append('"')
    return "".join(out)


def _format_instant(text):
    """An ISO-8601 instant in UTC, written with 0, 3, 6 or 9 fractional digits."""
    if not isinstance(text, str):
        raise ValueError("timestamp is not a string")
    match = _INSTANT.match(text)
    if not match:
        raise ValueError("timestamp %r is not an ISO-8601 instant ending in Z" % text)
    date, clock, fraction = match.groups()
    year, month, day = (int(part) for part in date.split("-"))
    hour, minute, second = (int(part) for part in clock.split(":"))
    datetime.datetime(year, month, day, hour, minute, second)  # rejects impossible dates
    nanos = int((fraction or "").ljust(9, "0"))
    if nanos == 0:
        suffix = ""
    elif nanos % 1_000_000 == 0:
        suffix = ".%03d" % (nanos // 1_000_000)
    elif nanos % 1_000 == 0:
        suffix = ".%06d" % (nanos // 1_000)
    else:
        suffix = ".%09d" % nanos
    return "%sT%s%sZ" % (date, clock, suffix)


def _encode(value):
    if value is None:
        return "null"
    if value is True:
        return "true"
    if value is False:
        return "false"
    if isinstance(value, int):
        return str(value)
    if isinstance(value, float):
        return java_double(value)
    if isinstance(value, str):
        return _encode_string(value)
    if isinstance(value, (list, tuple)):
        return "[" + ",".join(_encode(item) for item in value) + "]"
    if isinstance(value, dict):
        return "{" + ",".join(_encode_string(key) + ":" + _encode(value[key]) for key in sorted_keys(value)) + "}"
    raise TypeError("cannot write a %s" % type(value).__name__)


def canonical_event(event):
    """The canonical form of an audit event (a dict parsed from JSON), as a string."""
    if not isinstance(event, dict):
        raise ValueError("the event is not a JSON object")
    unknown = sorted(set(event) - set(FIELDS))
    if unknown:
        raise ValueError("unknown event field(s): " + ", ".join(unknown))
    parts = []
    for name in FIELDS:
        value = event.get(name)
        if name == "timestamp" and value is not None:
            text = _encode_string(_format_instant(value))
        else:
            text = _encode(value)
        parts.append(_encode_string(name) + ":" + text)
    return "{" + ",".join(parts) + "}"


def _reject_constant(name):
    raise ValueError("%s is not valid JSON" % name)


def _sealed_from(obj):
    if not isinstance(obj, dict):
        raise ValueError("the line is not a JSON object")
    unknown = sorted(set(obj) - SEALED_FIELDS)
    if unknown:
        raise ValueError("unknown field(s): " + ", ".join(unknown))
    for name in ("event", "chainIndex", "previousEventHash", "eventHash"):
        if obj.get(name) is None:
            raise ValueError("missing " + name)
    index = obj["chainIndex"]
    if isinstance(index, bool) or not isinstance(index, int):
        raise ValueError("chainIndex is not an integer")
    for name in ("previousEventHash", "eventHash"):
        if not isinstance(obj[name], str):
            raise ValueError(name + " is not a string")
    chain_id = obj.get("chainId")
    if chain_id is None or (isinstance(chain_id, str) and not chain_id.strip()):
        chain_id = "default"
    elif not isinstance(chain_id, str):
        raise ValueError("chainId is not a string")
    return Sealed(chain_id, index, obj["previousEventHash"], obj["eventHash"], canonical_event(obj["event"]))


def read_chains(path):
    """The sealed events of a JSONL file, grouped by chain id in order of first appearance."""
    chains = {}
    with open(path, encoding="utf-8") as handle:
        for number, line in enumerate(handle, 1):
            text = line.strip()
            if not text:
                continue
            try:
                sealed = _sealed_from(json.loads(text, parse_constant=_reject_constant))
            except (ValueError, TypeError) as error:
                raise VerifyError("failed to parse line %d: %s" % (number, error)) from None
            chains.setdefault(sealed.chain_id, []).append(sealed)
    return chains


def event_hash(previous_hash, canonical):
    return hashlib.sha256((previous_hash + "|").encode("ascii") + canonical.encode("utf-8")).hexdigest()


def first_failure(chain):
    """(chainIndex, reason) of the first event that breaks the chain, or None when it is intact."""
    previous = GENESIS_HASH
    expected = 0
    for sealed in chain:
        if sealed.chain_index != expected:
            return sealed.chain_index, "index gap"
        if sealed.previous_hash != previous:
            return sealed.chain_index, "previous-hash mismatch"
        if event_hash(previous, sealed.canonical) != sealed.event_hash:
            return sealed.chain_index, "event-hash mismatch"
        previous = sealed.event_hash
        expected += 1
    return None


def main(argv=None):
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 1 or args[0] in ("-h", "--help"):
        stream = sys.stdout if args[:1] in (["-h"], ["--help"]) else sys.stderr
        print("usage: verify.py <audit.jsonl>", file=stream)
        return 0 if stream is sys.stdout else 2
    path = Path(args[0])
    if not path.is_file():
        print("verify.py: file not found: %s" % path, file=sys.stderr)
        return 2
    try:
        chains = read_chains(path)
    except VerifyError as error:
        print("verify.py: %s" % error, file=sys.stderr)
        return 2
    except (OSError, UnicodeDecodeError) as error:
        print("verify.py: I/O error: %s" % error, file=sys.stderr)
        return 2
    total = 0
    for chain_id, chain in chains.items():
        total += len(chain)
        failure = first_failure(chain)
        if failure:
            print("verify.py: FAILED: chain integrity broken")
            if len(chains) > 1:
                print("  chain: %s" % chain_id)
            print("  first broken event: chainIndex=%d reason=%s" % failure)
            return 1
    if total == 0:
        print("verify.py: no events found", file=sys.stderr)
        return 2
    print("verify.py: OK (%d events)" % total)
    return 0


if __name__ == "__main__":
    sys.exit(main())
