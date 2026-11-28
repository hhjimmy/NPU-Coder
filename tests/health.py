# SPDX-License-Identifier: AGPL-3.0-only
"""Check integrity failure and EOF cleanup without editing the package."""
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

from probe import Worker

payload=Path(sys.argv[1]).resolve()
with TemporaryDirectory() as scratch:
    directory=Path(scratch)
    (directory/"present.bin").write_bytes(b"tampered")
    manifest=json.loads((payload/"model/manifest.json").read_text())
    manifest["files"]={"present.bin": "0"*64}
    (directory/"manifest.json").write_text(json.dumps(manifest))
    worker=Worker(payload,directory/"unused-cache",model=directory)
    try:
        _, state=worker.next()
        assert state["kind"]=="unavailable", state
        assert not (directory/"unused-cache").exists()
    finally:
        worker.close()
    print("Corrupted weights rejected before NPU compilation; exit",worker.process.returncode)
