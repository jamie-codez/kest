"""Tests for the version pins check. Run from the repository root: python3 -m unittest discover -s tools -p 'test_*.py'"""
import importlib.util
import unittest
from pathlib import Path

_spec = importlib.util.spec_from_file_location("check_docs_version", Path(__file__).with_name("check-docs-version.py"))
checker = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(checker)


def versions_in(line):
    return [m.group(1) for p in checker.DOC_PATTERNS for m in p.finditer(line)]


class PinPatterns(unittest.TestCase):
    def test_stable_pins_are_read_whole(self):
        self.assertEqual(versions_in("KEST_VERSION=2.7.0"), ["2.7.0"])
        self.assertEqual(versions_in("bom:v2.6.0"), ["2.6.0"])
        self.assertEqual(versions_in("Kest is at version `2.7.0`"), ["2.7.0"])

    def test_prerelease_pin_is_not_read_as_its_stable_core(self):
        self.assertEqual(versions_in("KEST_VERSION=2.6.0-dev.1"), ["2.6.0-dev.1"])
        self.assertEqual(versions_in("bom:2.6.0+build.7"), ["2.6.0+build.7"])

    def test_sentence_end_after_a_stable_version_is_not_part_of_it(self):
        self.assertEqual(versions_in("released packages are 2.7.0."), ["2.7.0"])


if __name__ == "__main__":
    unittest.main()
