"""Regression tests for the base directory of Markdown links and code spans."""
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


@pytest.mark.parametrize("title", ['"Title"', "'Title'", '(Title)'])
def test_link_title_forms_are_checked(tmp_path, title):
    (tmp_path / "guide.md").write_text(f"[link](missing.md {title})\n", encoding="utf-8")

    assert check(tmp_path) == ["guide.md:1: broken relative link -> missing.md"]


@pytest.mark.parametrize("title", ['"A \\"quoted\\" title"', "'It\\'s a title'"])
def test_link_title_escapes_are_checked(tmp_path, title):
    (tmp_path / "guide.md").write_text(f"[link](missing.md {title})\n", encoding="utf-8")

    assert check(tmp_path) == ["guide.md:1: broken relative link -> missing.md"]


@pytest.mark.parametrize(
    "line",
    ["[link](<missing file.md>)\n", "[ref]: <missing file.md>\n"],
)
def test_angle_targets_with_spaces_are_checked(tmp_path, line):
    (tmp_path / "guide.md").write_text(line, encoding="utf-8")

    assert check(tmp_path) == ["guide.md:1: broken relative link -> missing file.md"]


def test_reference_definition_is_checked(tmp_path):
    (tmp_path / "guide.md").write_text("[link][ref]\n\n[ref]: missing.md\n", encoding="utf-8")

    assert check(tmp_path) == ["guide.md:3: broken relative link -> missing.md"]


def test_reference_definition_external_and_existing_targets_are_skipped(tmp_path):
    (tmp_path / "README.md").touch()
    (tmp_path / "guide.md").write_text(
        "[ref]: https://example.com\n[local]: README.md\n", encoding="utf-8"
    )

    assert check(tmp_path) == []


def test_reference_definition_inside_fence_is_ignored(tmp_path):
    (tmp_path / "guide.md").write_text(
        "```markdown\n[ref]: missing.md\n```\n", encoding="utf-8"
    )

    assert check(tmp_path) == []


def test_tab_indented_reference_definition_is_ignored(tmp_path):
    (tmp_path / "guide.md").write_text("\t[ref]: missing.md\n", encoding="utf-8")

    assert check(tmp_path) == []


def test_footnote_definition_is_ignored(tmp_path):
    (tmp_path / "guide.md").write_text("[^1]: See the appendix.\n", encoding="utf-8")

    assert check(tmp_path) == []


def test_empty_angle_targets_are_ignored(tmp_path):
    (tmp_path / "guide.md").write_text("[link](<>)\n[ref]: <>\n", encoding="utf-8")

    assert check(tmp_path) == []


def test_untracked_directories_are_skipped(tmp_path):
    for directory in (".venv/pkg", "node_modules/x", "build", "site"):
        document = Path(directory) / "README.md"
        (tmp_path / document.parent).mkdir(parents=True)
        (tmp_path / document).write_text("[broken](missing.md)\n", encoding="utf-8")

    document = Path("docs") / "guide.md"
    (tmp_path / document.parent).mkdir()
    (tmp_path / document).write_text("[broken](missing.md)\n", encoding="utf-8")

    assert check(tmp_path) == [f"{document}:1: broken relative link -> missing.md"]


def test_tilde_fence_ignores_links(tmp_path):
    (tmp_path / "guide.md").write_text(
        "~~~markdown\n[example](related.md)\n~~~\n", encoding="utf-8"
    )

    assert check(tmp_path) == []


def test_link_after_tilde_fence_is_checked(tmp_path):
    (tmp_path / "guide.md").write_text(
        "~~~markdown\n[example](related.md)\n~~~\n[actual](missing.md)\n",
        encoding="utf-8",
    )

    assert check(tmp_path) == ["guide.md:4: broken relative link -> missing.md"]


@pytest.mark.parametrize(("outer", "inner"), [("```", "~~~"), ("~~~", "```")])
def test_different_fence_marker_does_not_close_block(tmp_path, outer, inner):
    (tmp_path / "guide.md").write_text(
        f"{outer}markdown\n{inner}\n[example](related.md)\n{outer}\n[actual](missing.md)\n",
        encoding="utf-8",
    )

    assert check(tmp_path) == ["guide.md:5: broken relative link -> missing.md"]


@pytest.mark.parametrize(("outer", "inner"), [("````", "```"), ("~~~~", "~~~")])
def test_longer_fence_containing_shorter_fence_closes_correctly(tmp_path, outer, inner):
    (tmp_path / "guide.md").write_text(
        f"{outer}markdown\n{inner}\n[example](related.md)\n{outer}\n[actual](missing.md)\n",
        encoding="utf-8",
    )

    assert check(tmp_path) == ["guide.md:5: broken relative link -> missing.md"]


@pytest.mark.parametrize(("marker", "closing"), [("```", "`````"), ("~~~", "~~~~~")])
def test_longer_closing_fence_closes_block(tmp_path, marker, closing):
    (tmp_path / "guide.md").write_text(
        f"{marker}markdown\n[example](related.md)\n{closing}\n[actual](missing.md)\n",
        encoding="utf-8",
    )

    assert check(tmp_path) == ["guide.md:4: broken relative link -> missing.md"]


def test_info_string_does_not_close_fence(tmp_path):
    (tmp_path / "guide.md").write_text(
        "```markdown\n```bash\n[example](related.md)\n```\n[actual](missing.md)\n",
        encoding="utf-8",
    )

    assert check(tmp_path) == ["guide.md:5: broken relative link -> missing.md"]


def test_inline_code_span_ignores_markdown_link(tmp_path):
    (tmp_path / "guide.md").write_text(
        "Use `[text](path/to/page.md)` here.\n", encoding="utf-8"
    )

    assert check(tmp_path) == []


def test_real_link_beside_inline_code_is_checked(tmp_path):
    (tmp_path / "guide.md").write_text(
        "`[text](example.md)` then [actual](missing.md)\n", encoding="utf-8"
    )

    assert check(tmp_path) == ["guide.md:1: broken relative link -> missing.md"]


def test_double_backtick_code_span_ignores_single_backtick(tmp_path):
    (tmp_path / "guide.md").write_text(
        "`` a ` [x](missing.md) ``\n", encoding="utf-8"
    )

    assert check(tmp_path) == []
