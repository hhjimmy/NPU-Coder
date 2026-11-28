# SPDX-License-Identifier: AGPL-3.0-only
"""Exercise the installed worker using its private pipe and a minimal environment."""
import argparse
import json
import os
from pathlib import Path
import queue
import subprocess
import threading
import time
import uuid

FRAME = "NPUCODER/1 "
ROOT = Path(__file__).resolve().parents[1]

class Worker:
    def __init__(self, payload, cache, model=None, trace=False):
        env = {k: v for k, v in os.environ.items() if k.upper() in {"SYSTEMROOT","WINDIR","TEMP","TMP","LOCALAPPDATA"}}
        env["PATH"] = str(Path(env["SYSTEMROOT"]) / "System32")
        env["OPENVINO_LOG_LEVEL"] = "3"
        if trace:
            env["NPUCODER_FIXTURE_TRACE"] = "1"
        self.process = subprocess.Popen([str(payload/"python/python.exe"), "-I", "-B", "-u",
            str(payload/"backend/worker.py"), str(model or payload/"model"), str(cache)], cwd=payload, env=env,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8",
            errors="replace", creationflags=subprocess.CREATE_NO_WINDOW)
        self.messages = queue.Queue()
        self.device = []
        self.stderr = []
        threading.Thread(target=self.read, daemon=True).start()
        threading.Thread(target=lambda: self.stderr.extend(self.process.stderr), daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            if line.startswith(FRAME):
                self.messages.put((time.perf_counter(), json.loads(line[len(FRAME):])))
            elif "EXECUTION_DEVICES:" in line or "NPU: Intel" in line:
                self.device.append(line.strip())
        self.messages.put((time.perf_counter(), {"kind":"eof"}))

    def request(self, prefix, suffix, op="complete", id=None, **metadata):
        id = id or str(uuid.uuid4())
        self.process.stdin.write(json.dumps(dict(op=op,id=id,prefix=prefix,suffix=suffix, **metadata))+"\n")
        self.process.stdin.flush()
        return id,time.perf_counter()

    def next(self):
        return self.messages.get(timeout=90)

    def close(self):
        self.process.stdin.close()
        self.process.wait(timeout=10)

def run(payload, cache):
    worker = Worker(payload,cache)
    try:
        _, ready = worker.next()
        if ready["kind"] != "ready":
            raise RuntimeError((ready,worker.stderr,worker.device))
        assert "EXECUTION_DEVICES: NPU" in worker.device
        assert any(x.startswith("NPU: Intel") for x in worker.device)
        result = {"ready":ready, "devices":worker.device}
        workloads = [
            ("single", "// Return exactly the integer 42.\nint answer() { return ", "; }\n"),
            ("multi", "void swap_int(int& a, int& b) {\n    ", "\n}"),
            ("unicode-fim", "// 整数加法 café 😀\nint add(int a, int b) { return ", "; }\n"),
        ]
        statement = "int twice(int x) { return x * 2; }\n"
        workloads += [(f"clipped-{length}", (statement * 24)[-length:] + "int f() { return ", "; }")
                      for length in (280, 512, 700)]
        result["cases"] = []
        for name,prefix,suffix in workloads:
            id, start = worker.request(prefix,suffix)
            parts,times = [],[]
            while True:
                now,msg = worker.next()
                assert msg["id"] == id
                if msg["kind"] == "delta":
                    parts.append(msg["text"])
                    times.append((now-start)*1000)
                    continue
                assert msg["kind"] == "done" and not msg["cancelled"], msg
                assert msg["metrics"]["input_tokens"] <= 128
                break
            row = {"case":name,"completion":"".join(parts),"chunks":len(parts),"delta_ms":times,
                   "ipc_full_ms":(now-start)*1000,**msg["metrics"]}
            result["cases"].append(row)
        multi = result["cases"][1]
        assert multi["chunks"] > 1 and "\n" in multi["completion"] and multi["delta_ms"][0] < multi["ipc_full_ms"] - 50
        assert "\ufffd" not in result["cases"][2]["completion"]

        old,_ = worker.request(workloads[1][1],workloads[1][2])
        time.sleep(.12)
        worker.request("","",op="cancel",id=old)
        new,start = worker.request(workloads[0][1],workloads[0][2])
        result["replacement"] = []
        while True:
            now,msg = worker.next()
            assert msg["id"] in (old,new)
            result["replacement"].append({**msg,"after_replace_ms":(now-start)*1000})
            if msg["id"] == new and msg["kind"] == "done":
                break
        assert any(m["id"]==old and m["kind"]=="done" and m["cancelled"] for m in result["replacement"])
        first_new = next(i for i,x in enumerate(result["replacement"]) if x["id"]==new)
        assert all(x["id"]==new for x in result["replacement"][first_new:])
        return result
    finally:
        worker.close()

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("payload",type=Path)
    parser.add_argument("cache",type=Path)
    parser.add_argument("output",type=Path)
    args=parser.parse_args()
    args.output.write_text(json.dumps(run(args.payload.resolve(),args.cache.resolve()),indent=2),encoding="utf-8")
