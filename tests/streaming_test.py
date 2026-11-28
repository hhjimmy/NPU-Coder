# SPDX-License-Identifier: AGPL-3.0-only
import unittest
from pathlib import Path
import sys

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from backend.streaming import Output, pack
from backend.engine import FIM_IDS

class Streaming(unittest.TestCase):
    def test_unicode_and_split_markers(self):
        parts = []
        out=Output("",parts.append)
        out.update("a\ufffd")
        out.update("a你好")
        out.update("a你好<|fim_")
        out.finish("a你好<|fim_pad|>")
        self.assertEqual(parts,["a","你好"])

    def test_append_only_suffix_and_math(self):
        parts=[]
        out=Output("; }",parts.append)
        out.update("a *")
        out.update("a * (b + c);")
        out.update("a * (b + c); }")
        out.finish("a * (b + c); }")
        self.assertEqual("".join(parts),"a * (b + c)")

    def test_multiline_and_indent(self):
        parts=[]
        out=Output("\n}",parts.append)
        out.update("int a = b;")
        out.update("int a = b;\n")
        out.update("int a = b;\n    b = a;")
        out.finish("int a = b;\n    b = a;\n}")
        self.assertEqual("".join(parts),"int a = b;\n    b = a;")

if __name__ == "__main__":
    unittest.main()
