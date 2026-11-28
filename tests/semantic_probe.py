# SPDX-License-Identifier: AGPL-3.0-only
"""Run Base-model code-comment experiments on the bundled NPU backend only."""
import json
from pathlib import Path
import sys

payload, cache, output = map(lambda x: Path(x).resolve(), sys.argv[1:4])
sys.path.insert(0, str(payload))
from backend.engine import Engine

examples = [
    ("math", "int twice(int x) { return x + x; }"),
    ("algorithm", "int max2(int a,int b) { return a > b ? a : b; }"),
    ("loop", "int sum(int* p, int n) { int r=0; for(int i=0;i<n;i++) r+=p[i]; return r; }"),
    ("state", "void update() { if(dir==RIGHT) ++x; if(dir==LEFT) --x; }"),
    ("class", "struct Stack { int top; void pop() { --top; } };"),
    ("interface", "int next_id();\nint user_id() { return next_id(); }"),
    ("module", "int area(int w,int h) { return w*h; }\nint perimeter(int w,int h) { return 2*(w+h); }"),
    ("chinese", "// 计算矩形面积\nint f(int a,int b) { return a*b; }"),
    ("english", "// Drop the last element\nvoid f() { --size; }"),
    ("ambiguous", "int f(int a, int b) { return a - b; }"),
    ("insufficient", "extern int x;"),
    ("changed", "int twice(int x) { return x / 2; }"),
]
engine = Engine(payload / "model", cache, 128)
rows = []
for name, source in examples:
    for template in ("fim", "fewshot"):
        example = "int square(int x) { return x*x; }\n// Purpose: computes the square of x.\n\n" if template == "fewshot" else ""
        prefix = example + source + "\n// Purpose:"
        # Both variants fit the same NPU configuration as the Phase 1 baseline.
        result = engine.complete(prefix, "\n", 16)
        rows.append({"case": name, "template": template, "source": source, **result})
        output.write_text(json.dumps({"load": engine.load, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")

