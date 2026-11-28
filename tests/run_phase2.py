# SPDX-License-Identifier: AGPL-3.0-only
"""Compare the two packaged workers with the same synthetic code and NPU cache."""
import json
from pathlib import Path
import sys
from probe import Worker

CASE = [
    ("single", "// Return exactly the integer 42.\nint answer() { return ", "; }\n"),
    ("multi", "void swap_int(int& a, int& b) {\n    ", "\n}"),
    ("unicode-fim", "// 整数加法 café 😀\nint add(int a, int b) { return ", "; }\n"),
    ("duplicate", "int twice(int x) { return x * 2; }\n"*7 + "int f() { return ", "; }"),
]
def run(payload, cache):
    worker = Worker(payload, cache)
    rows = []
    try:
        _, ready = worker.next()
        assert ready["kind"] == "ready", ready
        assert "EXECUTION_DEVICES: NPU" in worker.device
        assert any(x.startswith("NPU: Intel") for x in worker.device)
        for run in range(3):
            for name, prefix, suffix in CASE:
                identity, start = worker.request(prefix, suffix, language="C++")
                text, times = "", []
                while True:
                    now, item = worker.next()
                    assert item["id"] == identity, item
                    if item["kind"] == "delta":
                        text += item["text"]
                        times.append((now-start)*1000)
                    else:
                        assert item["kind"] == "done" and not item["cancelled"], item
                        break
                rows.append(dict(case=name, iteration=run, text=text, first_ipc_ms=times[0] if times else None,
                                 full_ipc_ms=(now-start)*1000, chunks=len(times), **item["metrics"]))
        return dict(ready=ready, device=worker.device, rows=rows)
    finally:
        worker.close()

if __name__ == "__main__":
    baseline, candidate, cache, output = map(lambda x: Path(x).resolve(), sys.argv[1:])
    data = {name: run(payload, cache) for name, payload in (("phase1", baseline), ("phase2", candidate))}
    output.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")

