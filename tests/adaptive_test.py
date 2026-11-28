# SPDX-License-Identifier: AGPL-3.0-only
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from backend.adaptive import Boundaries, generation_budget

class Adaptive(unittest.TestCase):
    def test_suffix_overlap_and_literals(self):
        guard = Boundaries("", "; }", 16)
        self.assertEqual(guard.inspect("a + b } ;"), "a + b ")
        self.assertEqual(guard.stop, "inline_suffix")
        self.assertEqual(Boundaries("", ") {", 16).inspect("f(\")\") + 2)"), "f(\")\") + 2")
        self.assertEqual(Boundaries("", ";", 16).inspect("';'"), "';'")

    def test_duplicate_and_legal_variation(self):
        guard = Boundaries("sum += values[i];\n    ", "", 64)
        self.assertEqual(guard.inspect("sum += values[i];\n"), "")
        self.assertEqual(guard.stop, "duplicate")
        guard = Boundaries("", "", 64)
        sample = "sum += values[i];\nsum += values[j];\n"
        self.assertEqual(guard.inspect(sample), sample)
        self.assertIsNone(guard.stop)
        self.assertEqual(guard.inspect(sample + sample), sample)

    def test_adaptive_budgets_and_incomplete_tail(self):
        self.assertEqual(generation_budget("int f() { return ", "; }", "C++"), 16)
        self.assertEqual(generation_budget("int f() {\n    ", "\n}", "C++"), 64)
        self.assertEqual(generation_budget("value = ", "", "Python"), 32)
        guard = Boundaries("", "", 16)
        self.assertEqual(guard.inspect("\n\n  first\nsecond"), "\n\n  first\nsecond")
        self.assertIsNone(guard.stop)
        closure = Boundaries("void f() {\n    auto fn = []() {\n        return ", "", 16)
        self.assertEqual(closure.inspect("1;\n    };\n    int next"), "1;\n    };\n")
        self.assertEqual(closure.stop, "block_boundary")
        repeat = Boundaries("total += value;\n    ", "", 32)
        repeat.inspect("total +=")
        self.assertEqual(repeat.publish_limit, 0)
        repeat.inspect("total += count;")
        self.assertIsNone(repeat.publish_limit)
        self.assertEqual(Boundaries("", "", 32).terminal("one();\npart", True), "one();")

if __name__ == "__main__":
    unittest.main()

