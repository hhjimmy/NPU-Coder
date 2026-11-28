# SPDX-License-Identifier: AGPL-3.0-only
"""Compare real packaged workers and keep source-level traces for synthetic fixtures only."""
import json
from pathlib import Path
from statistics import median
import sys

from probe import Worker

CASES = [
    ("expression", "// Return exactly the integer 42.\nint answer() { return ", "; }\n"),
    ("statement", "int inc(int n) {\n    int value = n;\n    ", "\n}"),
    ("swap", "void swap_int(int& a, int& b) {\n    ", "\n}"),
    ("branch", "int sign(int n) {\n    if (n < 0) {\n        ", "\n    }\n    return 0;\n}"),
    ("loop", "int sum(const int* a, int n) {\n    int total = 0;\n    for (int i=0; i<n; ++i) {\n        ", "\n    }\n    return total;\n}"),
    ("function", "// English fixture: compute the max of two integers.\nint max2(int a, int b) {\n    ", "\n}"),
    ("chinese-unicode", "// 整数加法 café 😀\nint add(int a, int b) { return ", "; }\n"),
    ("short-open-body", "int square(int x) {\n    return ", ""),
    ("short-lambda", "void outer() {\n    auto local = []() {\n        return ", ""),
    ("duplicate-context", "int twice(int x) { return x * 2; }\n"*7 + "int f() { return ", "; }"),
]

def run(payload, cache, trace, repeats):
    worker = Worker(payload, cache, trace=trace)
    rows = []
    try:
        _, ready = worker.next()
        assert ready["kind"] == "ready" and "EXECUTION_DEVICES: NPU" in worker.device
        for trial in range(repeats):
            for name, prefix, suffix in CASES:
                identity, start = worker.request(prefix, suffix, language="C++")
                text, times, frames = "", [], []
                while True:
                    now, packet = worker.next()
                    assert packet["id"] == identity, packet
                    elapsed = (now - start) * 1000
                    if packet["kind"] == "delta":
                        text += packet["text"]
                        times.append(elapsed)
                        frames.append(dict(ms=elapsed, text=packet["text"]))
                    elif packet["kind"] == "trim":
                        text = text.encode("utf-16-le")[:packet["length"]*2].decode("utf-16-le")
                        frames.append(dict(ms=elapsed, trim=packet["length"]))
                    else:
                        assert packet["kind"] == "done" and not packet["cancelled"], packet
                        break
                assert "\ufffd" not in text and "<|fim_" not in text
                metrics = packet["metrics"]
                assert metrics["input_tokens"] <= 128
                if trace:
                    assert metrics["transmitted"] == text
                rows.append(dict(case=name, trial=trial, completion=text, frames=frames,
                                 first_ipc_ms=times[0] if times else None, full_ipc_ms=elapsed, **metrics))
        return dict(device=worker.device, load=ready, rows=rows)
    finally:
        worker.close()

if __name__ == "__main__":
    baseline, candidate, cache, output = map(lambda x: Path(x).resolve(), sys.argv[1:])
    data = {"phase2": run(baseline, cache, False, 3), "phase2.1": run(candidate, cache, True, 3)}
    output.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    for phase, result in data.items():
        print(phase)
        for key in ("backend_ttft_ms", "first_ipc_ms", "first_line_ms", "full_ipc_ms",
                    "backend_decode_tokens_s", "host_cpu_ms", "rss_bytes"):
            values = [row[key] for row in result["rows"] if row.get(key) is not None]
            if values:
                print(key, round(median(values), 2), "n=", len(values))

