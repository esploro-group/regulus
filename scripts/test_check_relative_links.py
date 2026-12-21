"""Regression tests for the base directory of Markdown links."""
from pathlib import Path

import pytest

from check_relative_links import check


@pytest.mark.parametrize(
    ("target", "should_resolve"),
    [
        ("/README.md", True),
        ("/missing.md", False),
        ("/usr", False),
        ("../README.md", True),
    ],
)
def test_link_resolution(tmp_path, target, should_resolve):
    (tmp_path / "README.md").touch()
    document = Path("docs") / "guide.md"
    (tmp_path / document.parent).mkdir()
    (tmp_path / document).write_text(f"[link]({target})\n", encoding="utf-8")

    expected = [] if should_resolve else [f"{document}:1: broken relative link -> {target}"]
    assert check(tmp_path) == expected
