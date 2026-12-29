"""Tests for tools/verify.py, the reference verifier for the Regulus audit chain.

They use the published test vectors, the sample chains in examples/audit-chain, and edits of
those that must be caught, so a pass here means the Python canonical form agrees with the Java one.
"""
import copy
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))

import verify  # noqa: E402

VECTORS = ROOT / "platform/core/regulus-ai-observability/src/test/resources/audit-chain/vectors.json"
CHAIN = ROOT / "examples/audit-chain/chain.jsonl"
TAMPERED = ROOT / "examples/audit-chain/chain-tampered.jsonl"


def load_vectors():
    return json.loads(VECTORS.read_text(encoding="utf-8"))


def run(path):
    """Runs the verifier as a command, the way CI does."""
    done = subprocess.run([sys.executable, str(HERE / "verify.py"), str(path)],
                          capture_output=True, text=True)
    return done.returncode, done.stdout, done.stderr


def chain_lines():
    """The vectors' sealed chain as the JSON objects of a JSONL audit file."""
    return [
        {"event": copy.deepcopy(link["event"]), "chainId": "default", "chainIndex": link["chainIndex"],
         "previousEventHash": link["previousEventHash"], "eventHash": link["eventHash"],
         "signature": None, "keyId": ""}
        for link in load_vectors()["chain"]
    ]


class CanonicalForm(unittest.TestCase):
    def test_every_vector_matches_the_java_bytes(self):
        vectors = load_vectors()
        self.assertGreater(len(vectors["canonical"]), 0)
        for case in vectors["canonical"]:
            with self.subTest(case["name"]):
                self.assertEqual(verify.canonical_event(case["event"]), case["canonical"])

    def test_the_genesis_hash_is_the_vectors_genesis_hash(self):
        self.assertEqual(verify.GENESIS_HASH, load_vectors()["genesisHash"])

    def test_keys_sort_by_utf16_code_units_not_code_points(self):
        keys = {"\uff5e": 1, "\U0001F600": 1}
        self.assertEqual(verify.sorted_keys(keys), ["\U0001F600", "\uff5e"])


class JavaDouble(unittest.TestCase):
    def test_formats_like_java(self):
        cases = [(100.0, "100.0"), (1.0, "1.0"), (0.5, "0.5"), (1e21, "1.0E21"), (1e-7, "1.0E-7"),
                 (-0.0, "-0.0"), (123456789.0, "1.23456789E8"), (1e7, "1.0E7"), (9999999.0, "9999999.0"),
                 (0.001, "0.001"), (0.0001, "1.0E-4"), (1.5e300, "1.5E300"), (-2.5, "-2.5")]
        for value, expected in cases:
            with self.subTest(value):
                self.assertEqual(verify.java_double(value), expected)

    def test_refuses_values_json_cannot_hold(self):
        for value in (float("nan"), float("inf"), float("-inf")):
            with self.subTest(value):
                with self.assertRaises(ValueError):
                    verify.java_double(value)


class VerifyCommand(unittest.TestCase):
    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        self.addCleanup(self._dir.cleanup)

    def write(self, objects, name="chain.jsonl"):
        path = Path(self._dir.name) / name
        path.write_text("".join(json.dumps(o, ensure_ascii=False) + "\n" for o in objects), encoding="utf-8")
        return path

    def assert_fails(self, lines, index, reason):
        code, out, _ = run(self.write(lines))
        self.assertEqual(code, 1, out)
        self.assertIn(f"chainIndex={index}", out)
        self.assertIn(f"reason={reason}", out)

    def test_the_sample_chain_verifies(self):
        code, out, _ = run(CHAIN)
        self.assertEqual(code, 0, out)
        self.assertIn("OK (4 events)", out)

    def test_the_tampered_sample_fails_at_the_edited_event(self):
        code, out, _ = run(TAMPERED)
        self.assertEqual(code, 1, out)
        self.assertIn("chainIndex=2", out)
        self.assertIn("event-hash mismatch", out)

    def test_the_vectors_chain_verifies(self):
        code, out, _ = run(self.write(chain_lines()))
        self.assertEqual(code, 0, out)
        self.assertIn("OK (3 events)", out)

    def test_the_order_of_map_keys_in_the_file_does_not_matter(self):
        lines = chain_lines()
        details = lines[1]["event"]["details"]
        lines[1]["event"]["details"] = dict(reversed(list(details.items())))
        self.assertEqual(run(self.write(lines))[0], 0)

    def test_a_longer_fraction_in_a_timestamp_is_read_as_the_same_instant(self):
        lines = chain_lines()
        self.assertEqual(lines[1]["event"]["timestamp"], "2026-12-25T03:00:01.250Z")
        lines[1]["event"]["timestamp"] = "2026-12-25T03:00:01.250000Z"
        self.assertEqual(run(self.write(lines))[0], 0)

    def test_an_edited_event_is_caught(self):
        lines = chain_lines()
        lines[1]["event"]["message"] = "incident 43"
        self.assert_fails(lines, 1, "event-hash mismatch")

    def test_a_missing_event_is_a_gap(self):
        lines = chain_lines()
        del lines[1]
        self.assert_fails(lines, 2, "index gap")

    def test_swapped_events_are_caught(self):
        lines = chain_lines()
        lines[1], lines[2] = lines[2], lines[1]
        self.assert_fails(lines, 2, "index gap")

    def test_a_broken_link_is_caught(self):
        lines = chain_lines()
        lines[2]["previousEventHash"] = "f" * 64
        self.assert_fails(lines, 2, "previous-hash mismatch")

    def test_an_empty_file_is_not_a_pass(self):
        path = Path(self._dir.name) / "empty.jsonl"
        path.write_text("", encoding="utf-8")
        self.assertEqual(run(path)[0], 2)

    def test_a_missing_file_is_an_error(self):
        self.assertEqual(run(Path(self._dir.name) / "nope.jsonl")[0], 2)

    def test_a_line_that_is_not_json_is_an_error(self):
        path = Path(self._dir.name) / "bad.jsonl"
        path.write_text("this is not json\n", encoding="utf-8")
        self.assertEqual(run(path)[0], 2)

    def test_an_unknown_event_field_is_an_error(self):
        lines = chain_lines()
        lines[0]["event"]["surprise"] = 1
        self.assertEqual(run(self.write(lines))[0], 2)


if __name__ == "__main__":
    unittest.main()
