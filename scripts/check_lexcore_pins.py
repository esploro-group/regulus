#!/usr/bin/env python3
"""Verify that the lexcore provision pins recorded for regulus controls still match.

Each pin is a provision id plus the SHA-256 of its whitespace-normalised text,
exactly as computed by ``lexcore.hashing.text_sha256``. The corpus is read from
the ``lexcore`` package shipped at the pinned commit; ``--corpus`` allows an
offline check against a checkout (or a local copy) with the same layout.

Exits non-zero when a pin is missing, hashes to the empty text, or disagrees
with the current corpus text, printing the offending provision ids.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

EMPTY_SHA256 = hashlib.sha256(b"").hexdigest()
_WS = re.compile(r"\s+")
_HEX64 = re.compile(r"^[0-9a-f]{64}$")
DEFAULT_PINS = Path("platform/core/regulus-ai-compliance/src/main/resources/lexcore-pins.json")


def text_sha256(text: str) -> str:
    """Match lexcore.hashing.text_sha256 (Python Unicode whitespace)."""
    return hashlib.sha256(_WS.sub(" ", text).strip().encode("utf-8")).hexdigest()


def corpus_root(override: str | None) -> Path:
    if override:
        return Path(override)
    try:
        from lexcore.corpus import default_corpus_dir
    except ImportError as exc:
        raise SystemExit(
            "lexcore is not installed; run via "
            'uv run --no-project --with "lexcore @ git+https://github.com/esploro-group/lexcore@<commit>" '
            "python scripts/check_lexcore_pins.py, or pass --corpus <dir>"
        ) from exc
    return default_corpus_dir()


def load_doc(root: Path, source: str, doc: str) -> dict[str, dict]:
    path = root / source / f"{doc}.jsonl"
    if not path.is_file():
        raise SystemExit(f"corpus file not found: {path}")
    provisions: dict[str, dict] = {}
    with path.open(encoding="utf-8") as fh:
        for lineno, line in enumerate(fh, 1):
            if not line.strip():
                continue
            try:
                row = json.loads(line)
            except json.JSONDecodeError as exc:
                raise SystemExit(f"{path}:{lineno}: invalid JSON: {exc}") from exc
            if isinstance(row, dict) and isinstance(row.get("id"), str):
                provisions[row["id"]] = row
    return provisions


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pins", type=Path, default=DEFAULT_PINS)
    parser.add_argument("--corpus", help="corpus root directory (defaults to the lexcore package corpus)")
    args = parser.parse_args()

    if not args.pins.is_file():
        raise SystemExit(f"pins file not found: {args.pins}")
    data = json.loads(args.pins.read_text(encoding="utf-8"))
    bindings = data.get("bindings")
    if not isinstance(bindings, list) or not bindings:
        raise SystemExit(f"{args.pins}: expected a non-empty 'bindings' list")

    root = corpus_root(args.corpus)
    docs: dict[tuple[str, str], dict[str, dict]] = {}
    missing: list[str] = []
    changed: list[str] = []
    invalid: list[str] = []
    checked = 0
    empty_pins = 0

    for binding in bindings:
        label = f"{binding.get('profile')}:{binding.get('mechanism')}:{binding.get('clause')}"
        pins = binding.get("pins")
        if not isinstance(pins, list):
            invalid.append(f"{label}: pins is not a list")
            continue
        if not pins:
            empty_pins += 1
            continue
        for pin in pins:
            pid = pin.get("id")
            expected = pin.get("sha256")
            if not isinstance(pid, str) or not isinstance(expected, str) or not _HEX64.fullmatch(expected):
                invalid.append(f"{label}: malformed pin {pin!r}")
                continue
            parts = pid.split(":")
            if len(parts) < 3:
                invalid.append(f"{label}: malformed provision id {pid!r}")
                continue
            key = (parts[0], parts[1])
            if key not in docs:
                docs[key] = load_doc(root, *key)
            row = docs[key].get(pid)
            if row is None:
                missing.append(pid)
                continue
            actual = row.get("sha256")
            if not isinstance(actual, str) or not _HEX64.fullmatch(actual):
                invalid.append(f"{pid}: corpus row has no valid sha256")
                continue
            if actual == EMPTY_SHA256:
                invalid.append(f"{pid}: pin must not reference empty-text provision")
                continue
            actual_text = row.get("text")
            if isinstance(actual_text, str) and actual_text.strip() and text_sha256(actual_text) != actual:
                invalid.append(f"{pid}: corpus row sha256 disagrees with its own text")
                continue
            checked += 1
            if actual != expected:
                changed.append(pid)

    for pid in sorted(set(invalid)):
        print(f"invalid: {pid}")
    for pid in sorted(set(missing)):
        print(f"missing: {pid}")
    for pid in sorted(set(changed)):
        print(f"changed: {pid}")

    if invalid or missing or changed:
        print(
            f"FAILED: {len(set(changed))} changed, {len(set(missing))} missing, "
            f"{len(set(invalid))} invalid (of {checked} pins checked)"
        )
        return 1

    print(
        f"OK: {checked} pins across {len(bindings) - empty_pins} bindings "
        f"({empty_pins} explicitly unpinned) match lexcore corpus at {root}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
