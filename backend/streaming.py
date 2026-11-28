# SPDX-License-Identifier: AGPL-3.0-only
"""Short editor context and append-only FIM output."""
from backend.engine import STOP_TEXT, fim

def pack(engine, prefix, suffix):
    # Reserve about one quarter of the window for the immediate right context.
    for marker in STOP_TEXT:
        prefix, suffix = prefix.replace(marker, " "), suffix.replace(marker, " ")
    tail, right = prefix[-768:], suffix[:256]
    budget = engine.max_prompt
    while right and engine.encode(right).input_ids.shape[1] > budget // 4:
        right = right[:len(right) * 3 // 4]
    while True:
        encoded = engine.encode(fim(tail, right))
        if encoded.input_ids.shape[1] <= budget:
            return encoded, right
        tail = tail[len(tail) // 8 + 1:]

class Output:
    def __init__(self, suffix, emit):
        self.suffix = suffix
        self.emit = emit
        self.sent = ""
        self.latest = ""
        self.candidate = ""

    def update(self, text, final=False):
        for marker in (*STOP_TEXT, "\x60\x60\x60"):
            text = text.partition(marker)[0]
        # Keep replacement characters and partial stop markers out of the editor.
        text = text.partition("\ufffd")[0]
        if not final:
            for marker in (*STOP_TEXT, "\x60\x60\x60"):
                for length in range(min(len(marker)-1, len(text)), 0, -1):
                    if text.endswith(marker[:length]):
                        text = text[:-length]
                        break
        self.latest = text
        # Keep a matching right-context fragment in reserve until it diverges.
        right = self.suffix
        for length in range(min(len(right), len(text)), 0, -1):
            if text.endswith(right[:length]) and (not final or right[:length].strip()):
                text = text[:-length]
                break
        self.candidate = text
        if text.startswith(self.sent) and len(text) > len(self.sent) and text.strip():
            self.emit(text[len(self.sent):])
            self.sent = text

    def finish(self, raw):
        self.update(raw, final=True)
