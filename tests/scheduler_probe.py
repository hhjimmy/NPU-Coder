# SPDX-License-Identifier: AGPL-3.0-only
"""Run real NPU foreground replacement and exact-token cache isolation probes."""
import json
from pathlib import Path
import sys
import time
import uuid
from probe import Worker

payload, cache, output = map(lambda x: Path(x).resolve(), sys.argv[1:])
worker = Worker(payload, cache)
projects = [str(uuid.uuid4()) for _ in range(2)]
prefix = "// Return exactly 42\nint answer() { return "
suffix = "; }\n"

def until_done(identity, start):
    frames = []
    while True:
        now, frame = worker.next()
        frames.append(dict(frame, elapsed_ms=(now - start) * 1000))
        if frame.get("id") == identity and frame["kind"] in ("done", "error"):
            assert frame["kind"] == "done", frame
            return frames

try:
    _, ready = worker.next()
    assert ready["kind"] == "ready" and "EXECUTION_DEVICES: NPU" in worker.device
    hits = []
    for project in (projects[0], projects[0], projects[1], projects[1]):
        identity, start = worker.request(prefix, suffix, project=project)
        hits.append(until_done(identity, start)[-1]["metrics"]["token_cache_hit"])
    assert hits == [False, True, False, True], hits
    worker.request("", "", op="clear", id=projects[0])
    identity, start = worker.request(prefix, suffix, project=projects[0])
    assert not until_done(identity, start)[-1]["metrics"]["token_cache_hit"]

    builds = []
    for delay in (.050, .400, .640):
        semantic, _ = worker.request(
            "int area(int a,int b) { return a*b; }\nint twice(int a) { return a*2; }",
            "", op="semantic", project=projects[0])
        time.sleep(delay)
        fast, start = worker.request(prefix, suffix, project=projects[0])
        frames = until_done(fast, start)
        assert any(x.get("id") == semantic and x["kind"] == "done" and x["cancelled"] for x in frames)
        delta = next(i for i, x in enumerate(frames) if x["id"] == fast and x["kind"] == "delta")
        assert all(x["id"] == fast for x in frames[delta:])
        builds.append({"semantic_head_start_ms": delay * 1000, "frames": frames})
    output.write_text(json.dumps({"devices":worker.device, "token_cache_hits": hits,
                     "project_clear": True, "priority":builds}, indent=2), encoding="utf-8")
finally:
    worker.close()

