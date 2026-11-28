# SPDX-License-Identifier: AGPL-3.0-only
"""Evaluate FIM variants with synthetic C++ fixtures and compile-time assertions."""
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

payload, cache, compiler, output, semantic_results = map(lambda x: Path(x).resolve(), sys.argv[1:])
sys.path.insert(0, str(payload))
from backend.engine import Engine
from backend.adaptive import Boundaries, Tokens
from backend.streaming import Output

summaries = {r["case"]: r["completion"].strip().split("\n")[0]
             for r in json.loads(semantic_results.read_text(encoding="utf-8"))["rows"]
             if r["template"] == "fewshot"}
cases = [
    ("math", "constexpr int twice(int x) { return ", "; }\n",
     "constexpr int twice(int x);", "twice(-3)==-6 && twice(5)==10"),
    ("algorithm", "constexpr int max2(int a, int b) { return ", "; }\n",
     "constexpr int max2(int a, int b);", "max2(-1,-2)==-1 && max2(2,5)==5 && max2(5,5)==5"),
    ("chinese", "// 计算矩形面积\nconstexpr int area(int a, int b) { return ", "; }\n",
     "constexpr int area(int a, int b);", "area(4,7)==28 && area(0,7)==0"),
    ("interface", "constexpr int user_id() { return ", "; }\n",
     "constexpr int next_id() { return 17; }", "user_id()==17"),
    ("module", "constexpr int perimeter(int w, int h) { return ", "; }\n",
     "constexpr int area(int w,int h) { return w*h; }", "perimeter(3,5)==16 && perimeter(1,7)==16"),
]
os.environ["OPENVINO_LOG_LEVEL"] = "3"
engine = Engine(payload / "model", cache, 128)
tokens = Tokens(engine)
rows = []
with TemporaryDirectory(prefix="npucoder-semantic-") as tmp:
    fixture = Path(tmp) / "completion.cpp"
    for name, prefix, suffix, fact, assertion in cases:
        for mode in ("raw", "factual", "semantic", "both"):
            context = ""
            if mode in ("factual", "both"):
                context += fact + "\n"
            if mode in ("semantic", "both"):
                context += "// Purpose: " + summaries[name] + "\n"
            packed, right, _, _ = tokens.pack("fixture", prefix, suffix, context)
            chunks = []
            stream = Output(right, chunks.append)
            guard = Boundaries(prefix, right, 16)
            def callback(text):
                stream.update(guard.inspect(text))
                return guard.stop is not None
            result = engine.complete("", right, 16, encoded=packed, on_text=callback)
            raw = stream.latest if guard.stop else guard.terminal(result["raw"], result["output_tokens"] >= 16)
            stream.finish(raw)
            # Independently compile the exact insertion in its real source surroundings.
            completion = "".join(chunks)
            fixture.write_text(fact + "\n" + prefix + completion + suffix +
                               "\nstatic_assert(" + assertion + ");\n", encoding="utf-8")
            decision = subprocess.run([str(compiler), "-std=c++17", "-fsyntax-only", str(fixture)],
                                      capture_output=True, text=True, encoding="utf-8", errors="replace")
            rows.append(dict(case=name, mode=mode, completion=completion, passed=decision.returncode == 0,
                             diagnostics=decision.stderr, input_tokens=result["input_tokens"],
                             ttft_ms=result["backend_ttft_ms"]))
            output.write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")

