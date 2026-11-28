# SPDX-License-Identifier: AGPL-3.0-only
"""Check the release archive against the pinned Phase 1 model and the built sources."""
import hashlib
import json
from io import BytesIO
from pathlib import Path
import sys
from zipfile import ZipFile

archive, baseline, jar = map(Path, sys.argv[1:])
expected_files = json.loads(baseline.read_text(encoding="utf-8"))["files"]
root = Path(__file__).resolve().parents[1]
with ZipFile(archive) as bundle:
    assert bundle.testzip() is None, "Invalid archive CRC"
    manifest = json.loads(bundle.read("NPU-Coder/payload/model/manifest.json"))
    assert manifest["files"] == expected_files, "Model/tokenizer manifest changed"
    for name, expected in expected_files.items():
        with bundle.open("NPU-Coder/payload/model/" + name) as file:
            assert hashlib.file_digest(file, "sha256").hexdigest() == expected, name
    assert bundle.read("NPU-Coder/lib/npucoder.jar") == jar.read_bytes()
    for file in (root / "backend").glob("*.py"):
        assert bundle.read("NPU-Coder/payload/backend/" + file.name) == file.read_bytes(), file
    if manifest.get("project_license"):
        assert manifest["project_license"] == "AGPL-3.0-only"
        assert bundle.read("NPU-Coder/LICENSE") == (root / "LICENSE").read_bytes()
        source = bundle.read("NPU-Coder/" + manifest["project_source_archive"])
        assert hashlib.sha256(source).hexdigest() == manifest["project_source_sha256"]
        with ZipFile(BytesIO(source)) as sources:
            assert sources.testzip() is None
            for name in ("LICENSE", "plugin/Provider.kt", "backend/worker.py", "package.py"):
                assert sources.read("NPU-Coder/" + name) == (root / name).read_bytes()
with archive.open("rb") as file:
    digest = hashlib.file_digest(file, "sha256").hexdigest()
assert digest == archive.with_name("CHECKSUMS.sha256").read_text().split()[0]
print("PASS package CRC, model/tokenizer parity, source/JAR parity, release digest", archive.stat().st_size, digest)

