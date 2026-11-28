# SPDX-License-Identifier: AGPL-3.0-only
"""Single-resident, explicitly NPU-targeted GenAI pipeline."""
import os
from pathlib import Path
import time

import openvino_genai as genai
import psutil

FIM = ("<|fim_prefix|>", "<|fim_suffix|>", "<|fim_middle|>")
FIM_IDS = (151659, 151661, 151660)
STOP_IDS = {151643, 151644, 151645, 151659, 151660, 151661, 151662, 151663, 151664}
STOP_TEXT = (*FIM, "<|endoftext|>", "<|fim_pad|>", "<|repo_name|>", "<|file_sep|>",
             "<|im_start|>", "<|im_end|>")
PROCESS = psutil.Process()

def memory():
    mem = PROCESS.memory_info()
    cpu = PROCESS.cpu_times()
    return {"rss_bytes": mem.rss, "private_bytes": getattr(mem, "private", None),
            "system_available_bytes": psutil.virtual_memory().available,
            "host_cpu_seconds": cpu.user + cpu.system}

def fim(prefix, suffix):
    return FIM[0] + prefix + FIM[1] + suffix + FIM[2]

def clean(text, suffix):
    for marker in STOP_TEXT:
        text = text.split(marker, 1)[0]
    overlap = min(len(text), len(suffix))
    while overlap >= 3:
        if text.endswith(suffix[:overlap]) and any(c.isalnum() for c in suffix[:overlap]):
            return text[:-overlap]
        overlap -= 1
    return text

class TokenStream(genai.StreamerBase):
    def __init__(self, tokenizer, cancel, probe_visible=True, on_text=None):
        super().__init__()
        self.tokenizer = tokenizer
        self.cancel = cancel
        self.on_text = on_text
        self.probe_visible = probe_visible
        self.tokens = []
        self.times = []
        self.first_display = None
        self.cancel_ack = None

    def write(self, value):
        now = time.perf_counter()
        tokens = [value] if isinstance(value, int) else list(value)
        self.tokens.extend(tokens)
        self.times.extend([now] * len(tokens))
        if self.cancel is not None and self.cancel.is_set():
            self.cancel_ack = now
            return genai.StreamingStatus.CANCEL
        if self.probe_visible and self.first_display is None and self.tokens:
            text = self.tokenizer.decode(self.tokens)
            if any(c.isprintable() and not c.isspace() and c != "\ufffd" for c in text):
                self.first_display = time.perf_counter()
        if self.on_text is not None:
            if self.on_text(self.tokenizer.decode(self.tokens, skip_special_tokens=False)) is True:
                return genai.StreamingStatus.STOP
        return genai.StreamingStatus.RUNNING

    def end(self):
        pass

class Engine:
    def __init__(self, model, cache=None, max_prompt=4096, verbose=False):
        self.model = str(model)
        self.max_prompt = max_prompt
        config = {"MAX_PROMPT_LEN": max_prompt, "MIN_RESPONSE_LEN": 64,
                  "NPUW_DEVICES": "NPU", "NPUW_FALLBACK_EXEC": "NO"}
        if cache:
            Path(cache).mkdir(parents=True, exist_ok=True)
            config["NPUW_CACHE_DIR"] = str(Path(cache).resolve())
        if verbose:
            config["LOG_LEVEL"] = "LOG_DEBUG"
        before = memory()
        start = time.perf_counter()
        self.pipeline = genai.LLMPipeline(model, "NPU", **config)
        elapsed = (time.perf_counter() - start) * 1000
        self.tokenizer = self.pipeline.get_tokenizer()
        probe = self.encode(fim("a", "b")).input_ids.data[0].tolist()
        if tuple(x for x in probe if x in FIM_IDS) != FIM_IDS or probe[0] != FIM_IDS[0] or probe[-1] != FIM_IDS[-1]:
            raise ValueError(f"Unexpected FIM token sequence: {probe}")
        self.load = {"requested_device": "NPU", "init_ms": elapsed, "config": config,
                     "fim_probe_ids": probe, "before": before, "after": memory(), "pid": os.getpid()}

    def encode(self, prompt):
        return self.tokenizer.encode(prompt, add_special_tokens=False)

    def complete(self, prefix, suffix, limit, forced=False, cancel=None, encoded=None, on_text=None):
        before = memory()
        request_start = time.perf_counter()
        if encoded is None:
            encoded = self.encode(fim(prefix, suffix))
        input_count = encoded.input_ids.shape[1]
        if input_count > self.max_prompt:
            raise ValueError(f"{input_count} tokens exceeds {self.max_prompt} limit")
        if limit < 1 or input_count + limit > self.max_prompt + 64:
            raise ValueError("Prompt and output exceed the compiled NPU window")
        stream = TokenStream(self.tokenizer, cancel, on_text=on_text)
        cfg = self.pipeline.get_generation_config()
        cfg.do_sample = False
        cfg.max_new_tokens = limit
        cfg.min_new_tokens = limit if forced else 0
        cfg.ignore_eos = forced
        if not forced:
            cfg.stop_token_ids = STOP_IDS
        generate_start = time.perf_counter()
        result = self.pipeline.generate(encoded, cfg, stream)
        generated = time.perf_counter()
        ids = list(result.tokens[0]) if result.tokens else []
        raw = self.tokenizer.decode(ids, skip_special_tokens=False) if ids else ""
        after = memory()
        finished = time.perf_counter()
        metrics = result.perf_metrics
        def mean(name):
            fn = getattr(metrics, name, None)
            return fn().mean if fn is not None else None
        def from_start(ts):
            return (ts - generate_start) * 1000 if ts is not None else None
        # The stateful backend records the prompt-phase InferRequest as the first duration.
        # Calibrate the binding's raw duration units against its aggregate milliseconds.
        raw_steps = list(metrics.raw_metrics.token_infer_durations)
        total_inference_ms = mean("get_inference_duration")
        steps = []
        if raw_steps and total_inference_ms is not None:
            total_raw = sum(raw_steps)
            for divisor in (1, 1000):
                if abs(total_raw / divisor - total_inference_ms) <= 1:
                    steps = [duration / divisor for duration in raw_steps]
                    break
        prefill_ms = steps[0] if steps and steps[0] > 0 else None
        callbacks = stream.times
        first_token = callbacks[0] if callbacks else None
        decode_ms = (callbacks[-1] - callbacks[0]) * 1000 if len(callbacks) > 1 else None
        return {"input_tokens": input_count, "output_tokens": len(ids),
                "backend_output_tokens": metrics.get_num_generated_tokens(),
                "generated_token_ids": ids, "stream_token_ids": stream.tokens,
                "backend_ttft_ms": mean("get_ttft"), "backend_tpot_ms": mean("get_tpot"),
                "backend_decode_tokens_s": mean("get_throughput"),
                "backend_inference_ms": total_inference_ms,
                "inference_step_wall_ms": steps, "prefill_ms": prefill_ms,
                "prefill_tokens_s": input_count * 1000 / prefill_ms if prefill_ms else None,
                "tokenizer_and_setup_ms": (generate_start - request_start) * 1000,
                "callback_ttft_ms": from_start(first_token),
                "display_ttft_ms": from_start(stream.first_display),
                "request_display_ms": (stream.first_display - request_start) * 1000 if stream.first_display else None,
                "callback_tpot_ms": decode_ms / (len(callbacks) - 1) if decode_ms else None,
                "callback_decode_tokens_s": (len(callbacks) - 1) * 1000 / decode_ms if decode_ms else None,
                "generate_ms": from_start(generated), "e2e_ms": (finished - request_start) * 1000,
                "cancel_ack_ms": from_start(stream.cancel_ack),
                "rss_bytes": after["rss_bytes"], "private_bytes": after["private_bytes"],
                "system_available_bytes": after["system_available_bytes"],
                "system_available_delta_bytes": after["system_available_bytes"] - before["system_available_bytes"],
                "host_cpu_ms": (after["host_cpu_seconds"] - before["host_cpu_seconds"]) * 1000,
                "raw": raw, "completion": clean(raw, suffix)}






