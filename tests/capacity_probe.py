# SPDX-License-Identifier: AGPL-3.0-only
"""Measure input and output budgets on the pinned real NPU backend with synthetic code."""
import json
from pathlib import Path
import sys

payload, cache, output = map(lambda x: Path(x).resolve(), sys.argv[1:4])
sys.path.insert(0, str(payload))
from backend.engine import Engine, fim

rows = []
for capacity in (128, 256, 512):
    engine = Engine(payload / "model", cache, capacity)
    engine.complete("constexpr int g() { return ", "; }", 2)
    source = "int baseline(int n) { return n*2; }\n" * 150
    target = "constexpr int twice(int x) { return "
    suffix = "; }\n"
    low, high = 0, len(source)
    while low < high:
        mid = (low + high + 1) // 2
        prefix = (source[-mid:] if mid else "") + target
        if engine.encode(fim(prefix, suffix)).input_ids.shape[1] <= capacity:
            low = mid
        else:
            high = mid - 1
    prefix = (source[-low:] if low else "") + target
    for run in range(3):
        result = engine.complete(prefix, suffix, 8)
        rows.append(dict(case="input", capacity=capacity, run=run, **result))
    if capacity == 128:
        for limit in (16, 32, 64, 96, 128):
            prefix = "void swap_int(int& a, int& b) {\n    "
            result = engine.complete(prefix, "\n}", limit)
            rows.append(dict(case="output", capacity=capacity, configured_limit=limit, **result))
    output.write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")
    del engine

