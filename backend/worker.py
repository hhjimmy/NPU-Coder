# SPDX-License-Identifier: AGPL-3.0-only
"""Private stdin/stdout service owned by one IDE application."""
import hashlib
import importlib.metadata
import json
import os
from pathlib import Path
import sys
import threading
import time

FRAME = "NPUCODER/1 "
MAX_LINE = 32768
OUTPUT_LOCK = threading.Lock()

def send(kind, request_id=None, **fields):
    with OUTPUT_LOCK:
        sys.stdout.write(FRAME + json.dumps(dict(kind=kind, id=request_id, **fields)) + "\n")
        sys.stdout.flush()

class Requests:
    def __init__(self):
        self.condition = threading.Condition()
        self.pending = None
        self.active = None
        self.clear_projects = set()

    def receive(self):
        while True:
            line = sys.stdin.buffer.readline(MAX_LINE + 1)
            if not line or len(line) > MAX_LINE:
                os._exit(0)
            try:
                message = json.loads(line)
                if not isinstance(message, dict):
                    continue
                name, identity = message.get("op"), message.get("id")
                if not isinstance(identity, str) or len(identity) != 36:
                    continue
                if name in ("complete", "semantic") and not all(
                    isinstance(message.get(key, ""), str) and len(message.get(key, "")) <= size
                    for key, size in (("prefix", 768), ("suffix", 256), ("context", 480),
                                      ("project", 36), ("language", 40))
                ):
                    continue
            except (ValueError, TypeError):
                continue
            with self.condition:
                if name == "complete" or name == "semantic":
                    if name == "semantic" and (self.active or self.pending):
                        send("done", identity, cancelled=True, metrics={})
                        continue
                    if self.active:
                        self.active[1].set()
                    self.pending = message
                    self.condition.notify()
                elif name == "cancel":
                    if self.pending and self.pending["id"] == identity:
                        self.pending = None
                    if self.active and self.active[0] == identity:
                        self.active[1].set()
                elif name == "clear" and len(self.clear_projects) < 32:
                    self.clear_projects.add(identity)
                    self.condition.notify()

    def take(self, tokens):
        with self.condition:
            while True:
                self.condition.wait_for(lambda: self.pending is not None or self.clear_projects)
                for project in self.clear_projects:
                    tokens.clear(project)
                self.clear_projects.clear()
                if self.pending is not None:
                    message, self.pending = self.pending, None
                    cancel = threading.Event()
                    self.active = (message["id"], cancel)
                    return message, cancel

    def finish(self):
        with self.condition:
            self.active = None

def verify(model):
    data = json.loads((model / "manifest.json").read_text(encoding="utf-8"))
    for filename, expected in data["files"].items():
        if Path(filename).name != filename:
            raise ValueError("Invalid bundle manifest")
        with (model / filename).open("rb") as file:
            if hashlib.file_digest(file, "sha256").hexdigest() != expected:
                raise ValueError("Bundle integrity failure")
    for name, version in data["runtime"].items():
        if importlib.metadata.version(name) != version:
            raise ValueError("Bundle runtime version mismatch")
    return data["context_tokens"]

def main():
    requests = Requests()
    start = time.perf_counter()
    model, cache = map(Path, sys.argv[1:3])
    try:
        budget = verify(model)
        import openvino as ov
        ov.Core().get_property("NPU", "FULL_DEVICE_NAME")
        from backend.engine import Engine, STOP_IDS
        from backend.streaming import Output
        from backend.adaptive import Boundaries, Tokens, SEMANTIC_EXAMPLE, generation_budget
        threading.Thread(target=requests.receive, daemon=True, name="ide-commands").start()
        engine = Engine(model, cache, budget)
        engine.complete("int add(int a, int b) { return ", "; }", 2)
        tokens = Tokens(engine)
    except Exception:
        send("unavailable", reason="Intel NPU initialization or bundle verification failed")
        return
    send("ready", ms=(time.perf_counter()-start)*1000, **engine.load)
    while True:
        message, cancel = requests.take(tokens)
        identity = message["id"]
        try:
            prefix, suffix = message.get("prefix", ""), message.get("suffix", "")
            semantic = message["op"] == "semantic"
            if semantic:
                prefix, suffix = SEMANTIC_EXAMPLE + prefix[-280:] + "\n// Purpose:", "\n"
            encoded, packed_right, hit, enriched = tokens.pack(
                message.get("project", ""), prefix, suffix, "" if semantic else message.get("context", ""))
            budget = 16 if semantic else generation_budget(prefix, suffix, message.get("language", ""))
            boundary = Boundaries(prefix, packed_right, budget)
            sent = ""
            first_line = None
            preview_trace = [] if os.environ.get("NPUCODER_FIXTURE_TRACE") == "1" else None
            started = time.perf_counter()
            def publish(text, final=False):
                nonlocal sent, first_line
                if cancel.is_set():
                    return
                if final and sent.startswith(text) and sent != text:
                    send("trim", identity, length=len(text.encode("utf-16-le")) // 2)
                    sent = text
                if not text.startswith(sent):
                    return
                end = len(text) if not semantic or final else text.rfind("\n") + 1
                if not final and boundary.publish_limit is not None:
                    end = min(end, boundary.publish_limit)
                if end > len(sent) and text[:end].strip():
                    delta = text[len(sent):end]
                    send("delta", identity, text=delta)
                    sent = text[:end]
                    if preview_trace is not None:
                        preview_trace.append(delta)
                complete_lines = sent.split("\n") if final else sent.split("\n")[:-1]
                if first_line is None and any(line.strip() for line in complete_lines):
                    first_line = (time.perf_counter() - started) * 1000

            stream = Output(packed_right, lambda _: None)
            def on_text(text):
                filtered = boundary.inspect(text.replace("\r\n", "\n").replace("\r", "\n"))
                stream.update(filtered)
                publish(stream.candidate)
                return boundary.stop is not None

            result = engine.complete("", packed_right, budget, cancel=cancel, encoded=encoded, on_text=on_text)
            if not cancel.is_set():
                if boundary.stop:
                    raw = stream.latest
                else:
                    raw = result["raw"].replace("\r\n", "\n").replace("\r", "\n")
                    raw = boundary.terminal(raw, result["output_tokens"] >= budget and not semantic)
                stream.finish(raw)
                final_text = stream.candidate
                if "\n" in final_text and not final_text.rsplit("\n", 1)[-1].strip():
                    final_text = final_text.rstrip(" \t\n")
                publish(final_text, final=True)
            keys = ("input_tokens", "output_tokens", "backend_ttft_ms", "backend_decode_tokens_s", "e2e_ms",
                    "display_ttft_ms", "prefill_ms", "rss_bytes", "host_cpu_ms", "cancel_ack_ms")
            metrics = {k: result[k] for k in keys}
            ids = result["stream_token_ids"]
            last_token = ids[-1] if ids else None
            if cancel.is_set():
                stop = "cancelled"
            elif boundary.stop:
                stop = boundary.stop
            elif last_token in STOP_IDS:
                stop = "eos" if last_token == 151643 else "fim_stop_token"
            elif result["backend_output_tokens"] >= budget:
                stop = "token_budget"
            else:
                # GenAI can consume EOS internally without exposing it to the callback.
                stop = "backend_end"
            metrics.update(first_line_ms=first_line, token_cache_hit=hit, enriched=enriched,
                           generation_budget=budget, stop=stop,
                           raw_lines=len(result["raw"].strip().splitlines()),
                           valid_lines=len(sent.strip().splitlines()))
            if preview_trace is not None:
                metrics.update(raw=result["raw"], inspected=stream.latest,
                               filtered=stream.candidate, ipc=preview_trace, transmitted=sent)
            requests.finish()
            send("done", identity, cancelled=cancel.is_set(), metrics=metrics)
        except Exception:
            requests.finish()
            send("error", identity)

if __name__ == "__main__":
    main()

