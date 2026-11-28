# SPDX-License-Identifier: AGPL-3.0-only
"""Bounded prompt assembly and generation policy for the single NPU worker."""
from collections import OrderedDict
import re
import time

from backend.engine import STOP_TEXT, fim

CONTEXT = 128
MAX_GENERATION = 64
SEMANTIC_EXAMPLE = "int square(int x) { return x*x; }\n// Purpose: computes the square of x.\n\n"

def generation_budget(prefix, suffix, language):
    line = prefix.rsplit("\n", 1)[-1].strip()
    right = suffix.split("\n", 1)[0].strip()
    if right and right[0] not in "}]":
        return 16
    if re.search(r"\b(return|throw|yield)\s*[^;]*$", line):
        return 16
    previous = prefix.rstrip().rsplit("\n", 1)[-1]
    if previous.endswith(("{", ":")) or re.match(r"(for|while|if|def|class|fun|fn)\b", line):
        return 64 if language.lower() not in {"", "text"} else 32
    return 32

def sanitize(text):
    for marker in STOP_TEXT:
        text = text.replace(marker, " ")
    return text

class Tokens:
    """Reuse only the exact encoded FIM sequence. Never concatenate tokenized fragments."""
    def __init__(self, engine, capacity=32):
        self.engine = engine
        self.capacity = capacity
        self.entries = OrderedDict()

    def encode(self, project, prompt):
        key = project, prompt
        if key in self.entries:
            self.entries.move_to_end(key)
            return self.entries[key], True
        encoded = self.engine.encode(prompt)
        self.entries[key] = encoded
        if len(self.entries) > self.capacity:
            self.entries.popitem(last=False)
        return encoded, False

    def clear(self, project):
        for key in list(self.entries):
            if key[0] == project:
                del self.entries[key]

    def pack(self, project, prefix, suffix, context=""):
        tail, right = sanitize(prefix)[-768:], sanitize(suffix)[:256]
        if len(context) > 480:
            context = ""
        lines = sanitize(context).splitlines(keepends=True)
        budget = self.engine.max_prompt
        while right and self.engine.encode(right).input_ids.shape[1] > budget // 4:
            right = right[:len(right) * 3 // 4]
        # Prefer keeping L0 intact. If it consumes the budget, omit enrichment first.
        while True:
            encoded, hit = self.encode(project, fim("".join(lines) + tail, right))
            if encoded.input_ids.shape[1] <= budget:
                return encoded, right, hit, bool(lines)
            if lines:
                lines.pop()
            else:
                tail = tail[len(tail) // 8 + 1:]

class Boundaries:
    def __init__(self, prefix, suffix, limit):
        previous = prefix.split("\n")[:-1]
        self.recent = [line.strip() for line in previous[-3:] if line.strip()]
        self.suffix = suffix
        self.limit = limit
        line = prefix.rsplit("\n", 1)[-1]
        self.cursor_indent = len(line) - len(line.lstrip(" \t"))
        self.stop = None
        self.publish_limit = None
        self.start = time.perf_counter()

    def inspect(self, text):
        """Stop on exact repeated meaningful lines or blocks at line boundaries."""
        if self.limit == 16 and self.suffix and not self.suffix.startswith("\n"):
            cut = self.inline_overlap(text)
            if cut is not None:
                self.stop = "inline_suffix"
                return text[:cut]
        lines = text.split("\n")
        seen = []
        self.publish_limit = None
        cut = 0
        for line in lines[:-1]:
            code = line.strip()
            if len(code) >= 8 and (
                (not seen and self.recent and code == self.recent[-1]) or
                (seen and code == seen[-1][0])
            ):
                self.stop = "duplicate"
                return text[:cut]
            if code:
                if len(seen) >= 3 and seen[-3][0] == seen[-1][0] and seen[-2][0] == code:
                    self.stop = "duplicate_block"
                    return text[:seen[-1][1]]
                if len(seen) >= 2 and seen[-2][0] == code:
                    self.publish_limit = cut
                else:
                    self.publish_limit = None
                seen.append((code, cut))
            cut += len(line) + 1
            indent = len(line) - len(line.lstrip(" \t"))
            if code in ("}", "};") and (indent == 0 or self.limit == 16 and indent < self.cursor_indent):
                self.stop = "block_boundary"
                return text[:cut]
        fragment = lines[-1].strip()
        previous = seen[-1][0] if seen else self.recent[-1] if self.recent else ""
        if fragment and len(previous) >= 8 and previous.startswith(fragment):
            self.publish_limit = cut if self.publish_limit is None else min(cut, self.publish_limit)
        if time.perf_counter() - self.start > 10:
            self.stop = "time_limit"
            return text[:cut]
        return text

    def inline_overlap(self, text):
        right = self.suffix.lstrip().split("\n", 1)[0]
        if not right or right[0] not in ";)}],":
            return None
        stack = []
        quote = None
        escaped = False
        for index, char in enumerate(text):
            if quote:
                if escaped:
                    escaped = False
                elif char == "\\":
                    escaped = True
                elif char == quote:
                    quote = None
            elif char in ("'", '"', chr(96)):
                quote = char
            elif char in "([{":
                stack.append(char)
            elif stack and (stack[-1], char) in {("(", ")"), ("[", "]"), ("{", "}")}:
                stack.pop()
            elif not stack and (char == right[0] or right[0] == ";" and char in ";}"):
                return index
        return None

    def terminal(self, text, exhausted):
        if self.stop or not exhausted:
            return text
        # A budget cutoff can split an identifier or literal. Preserve completed lines.
        if text.rstrip().endswith((";", "}", "{", ":")):
            return text
        return text.rpartition("\n")[0]

