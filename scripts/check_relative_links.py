#!/usr/bin/env python3
"""Fail if a relative Markdown link outside documentation/docs points to a missing path.

External URLs, mailto: links and pure #anchors are skipped. Links inside
backtick or tilde fenced code blocks and inline code spans are ignored, so
template examples never fail the check.
"""
import re
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

LINK = re.compile(
    r"!?\[[^\]]*\]\(\s*(?:<(?P<angle>[^<>\n]*)>|(?P<bare>[^\s)]+))"
    r"(?:\s+(?:\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|\((?:\\.|[^)\\])*\)))?\s*\)"
)
REFERENCE = re.compile(
    r"^ {0,3}\[(?!\^)[^\]]+\]:\s*(?:<(?P<angle>[^<>\n]*)>|(?P<bare>[^\s>]+))"
)
CODE_SPAN = re.compile(r"(`+)(?!`).+?(?<!`)\1(?!`)")
FENCE = re.compile(r"(`{3,}|~{3,})")
SKIP_PREFIXES = ("http://", "https://", "mailto:", "#", "//")
SKIP_DIRS = {"node_modules", "build", "site"}

def check(root: Path) -> list[str]:
    broken = []
    for md in sorted(root.rglob("*.md")):
        rel = md.relative_to(root)
        # documentation/docs is excluded: mkdocs build --strict already validates it.
        if any(part.startswith(".") or part in SKIP_DIRS for part in rel.parts) or rel.parts[:2] == ("documentation", "docs"):
            continue
        fence = None  # (marker, length) of the opening fence
        for lineno, line in enumerate(md.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
            stripped = line.lstrip()
            match = FENCE.match(stripped)
            if match:
                run = match.group(1)
                marker, length = run[0], len(run)
                if fence is None:
                    fence = (marker, length)
                elif (
                    marker == fence[0]
                    and length >= fence[1]
                    and not stripped[length:].strip()
                ):
                    fence = None
                continue
            if fence is not None:
                continue
            line = CODE_SPAN.sub("", line)
            targets = [
                match.group("angle") if match.group("angle") is not None else match.group("bare")
                for match in LINK.finditer(line)
            ]
            targets.extend(
                match.group("angle") if match.group("angle") is not None else match.group("bare")
                for match in REFERENCE.finditer(line)
            )
            for target in targets:
                if target.startswith(SKIP_PREFIXES):
                    continue
                path_part = unquote(urlsplit(target).path)
                if not path_part:
                    continue
                if path_part.startswith("/"):
                    destination = root / path_part.lstrip("/")
                else:
                    destination = md.parent / path_part
                if not destination.resolve().exists():
                    broken.append(f"{rel}:{lineno}: broken relative link -> {target}")
    return broken

if __name__ == "__main__":
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    problems = check(root)
    if problems:
        print("\n".join(problems))
        sys.exit(1)
    print("All relative Markdown links outside documentation/docs resolve.")
