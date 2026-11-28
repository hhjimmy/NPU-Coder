# SPDX-License-Identifier: AGPL-3.0-only
"""Build the single Windows x64 offline plugin ZIP from pinned local inputs."""
import argparse
import hashlib
import importlib.metadata as metadata
import json
from pathlib import Path
import shutil
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent
VERSION = "0.2.1-alpha"
REVISION = "8123ea2e9354afb7ffcc6c8641d1b2f5ecf18301"
SOURCE_SHA = "aff8914ec707fcaf9e2d4dc97197cded50b1c63e1d3a7a82e56f54d83ea47f80"
EMBED_SHA = "d297e5ff019966817ad8502465176139f2d3d840fa4ed84b13bed399a6ab1f15"
IR_SHA = "88966535012e1891343ba37ae7485711b23ad5935759f82bd0f9a7071c2c2a2f"
RUNTIME = {"openvino": "2026.4.1", "openvino-genai": "2026.4.1.0",
           "openvino-tokenizers": "2026.4.1.0", "openvino-telemetry": "2025.2.0",
           "numpy": "2.4.6", "packaging": "26.4", "psutil": "7.2.2"}
PACKAGES = ["openvino", "openvino_genai", "openvino_tokenizers", "openvino_telemetry",
            "numpy", "numpy.libs", "packaging", "psutil"]

def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def copy_phase0_payload(a, payload):
    source = a.phase0 / "models/base-0.5B"
    data = json.loads((source / "source.json").read_text())
    if data["repo"] != "Qwen/Qwen2.5-Coder-0.5B" or data["revision"] != REVISION:
        raise ValueError("Wrong source model")
    if sha(source / "model.safetensors") != SOURCE_SHA:
        raise ValueError("Upstream weights changed")
    ir = a.phase0 / "models/ir-0.5B-sym128"
    weights = ir / "openvino_model.bin"
    if weights.stat().st_size != 321326157 or sha(weights) != IR_SHA:
        raise ValueError("Phase 0 IR weights changed")
    if sha(a.python_embed) != EMBED_SHA:
        raise ValueError("Python embed archive does not match python.org")
    model = payload / "model"
    shutil.copytree(ir, model, ignore=shutil.ignore_patterns("*.blob", "__pycache__"))
    shutil.copy2(source / "LICENSE", model / "LICENSE")
    python = payload / "python"
    with ZipFile(a.python_embed) as embed:
        if set(x for x in ("python.exe", "python314.dll", "python314.zip", "LICENSE.txt")
               if x in embed.namelist()) != {"python.exe", "python314.dll", "python314.zip", "LICENSE.txt"}:
            raise ValueError("Not the expected Python embedded distribution")
        embed.extractall(python)
    (python / "python314._pth").write_text("python314.zip\n.\npackages\n..\n", encoding="ascii")
    packages = python / "packages"
    installed = a.phase0 / ".venv/Lib/site-packages"
    excluded = shutil.ignore_patterns("__pycache__", "*.pyc", "tests", "test")
    for package in PACKAGES:
        shutil.copytree(installed / package, packages / package, ignore=excluded)
    for name, version in RUNTIME.items():
        candidates = [d for d in metadata.distributions(path=[str(installed)])
                      if d.metadata["Name"].lower().replace("_", "-") == name and d.version == version]
        if len(candidates) != 1:
            raise ValueError(f"Expected one wheel metadata directory for {name} {version}")
        # The private site directory keeps the wheel metadata and its license files.
        origin = installed / (name.replace("-", "_") + "-" + version + ".dist-info")
        shutil.copytree(origin, packages / origin.name)
def copy_bundle_payload(bundle, expected_sha, stage):
    if not expected_sha or sha(bundle) != expected_sha.lower():
        raise ValueError("Runtime bundle SHA-256 does not match the expected digest")
    with ZipFile(bundle) as archive:
        for entry in archive.infolist():
            name = entry.filename
            if entry.is_dir() or not name.startswith(("NPU-Coder/payload/model/", "NPU-Coder/payload/python/")):
                continue
            parts = name.split("/")[1:]
            if any(not part or part in {".", ".."} or ":" in part or chr(92) in part for part in parts):
                raise ValueError(f"Unsafe runtime entry: {name}")
            target = stage.joinpath(*parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(entry) as source, target.open("xb") as output:
                shutil.copyfileobj(source, output)


def write_source_archive(target):
    roots = (
        "LICENSE", "LICENSING.md", "THIRD_PARTY.md", "README.md", "REPRODUCTION.md",
        "PHASE2_1_REPORT.md", "PHASE2_ARCHITECTURE.md", "MODEL_MANIFEST.json", "CHANGELOG.md", ".gitignore",
        "package.py",
    )
    paths = [ROOT / name for name in roots]
    for folder, suffixes in (
        ("plugin", {".kt", ".xml", ".ps1"}),
        ("backend", {".py"}),
        ("tests", {".kt", ".xml", ".ps1", ".py"}),
        ("evidence", {".png", ".json", ".md"}),
    ):
        paths.extend(p for p in (ROOT / folder).iterdir() if p.is_file() and p.suffix in suffixes)
    with ZipFile(target, "w", ZIP_DEFLATED) as archive:
        for path in sorted(paths):
            archive.write(path, (Path("NPU-Coder") / path.relative_to(ROOT)).as_posix())


def main():
    cli = argparse.ArgumentParser()
    inputs = cli.add_mutually_exclusive_group(required=True)
    inputs.add_argument("--phase0", type=Path)
    inputs.add_argument("--runtime-bundle", type=Path)
    cli.add_argument("--runtime-sha256")
    cli.add_argument("--jar", type=Path, required=True)
    cli.add_argument("--python-embed", type=Path)
    cli.add_argument("--stage", type=Path, required=True)
    cli.add_argument("--output", type=Path, required=True)
    a = cli.parse_args()
    if a.phase0 and not a.python_embed:
        cli.error("--phase0 requires --python-embed")
    stage = a.stage / "NPU-Coder"
    stage.mkdir(parents=True, exist_ok=False)
    lib, payload = stage / "lib", stage / "payload"
    lib.mkdir()
    shutil.copy2(a.jar, lib / "npucoder.jar")
    if a.phase0:
        copy_phase0_payload(a, payload)
    else:
        copy_bundle_payload(a.runtime_bundle, a.runtime_sha256, stage)
    model = payload / "model"
    manifest = json.loads((ROOT / "MODEL_MANIFEST.json").read_text(encoding="utf-8"))
    model_files = {f.name: sha(f) for f in model.iterdir() if f.is_file() and f.name != "manifest.json"}
    if model_files != manifest["files"] or model_files.get("openvino_model.bin") != IR_SHA:
        raise ValueError("Model or tokenizer differs from the pinned release")
    if manifest["plugin_version"] != VERSION or manifest["runtime"] != RUNTIME:
        raise ValueError("Build inputs do not match the release manifest")

    backend = payload / "backend"
    backend.mkdir()
    for path in (ROOT / "backend").glob("*.py"):
        shutil.copy2(path, backend / path.name)
    source_archive = f"NPU-Coder-{VERSION}-source.zip"
    write_source_archive(stage / source_archive)
    (stage / "SOURCE.md").write_text(
        f"# NPU-Coder source\n\nThe accompanying {source_archive} includes "
        "the corresponding NPU-Coder source and build scripts. See LICENSE and THIRD_PARTY.md "
        "for the terms applicable to the product and separately bundled components.\n",
        encoding="utf-8",
    )
    manifest["project_license"] = "AGPL-3.0-only"
    manifest["project_source_archive"] = source_archive
    manifest["project_source_sha256"] = sha(stage / source_archive)
    serialized = json.dumps(manifest, indent=2, sort_keys=True) + "\n"
    (model / "manifest.json").write_text(serialized, encoding="utf-8")
    for name in ("LICENSE", "LICENSING.md", "THIRD_PARTY.md"):
        shutil.copy2(ROOT / name, stage / name)
    a.output.parent.mkdir(parents=True, exist_ok=True)
    a.output.with_name("MANIFEST.json").write_text(serialized, encoding="utf-8")
    candidate = a.output.with_suffix(".building")
    with ZipFile(candidate, "w", ZIP_DEFLATED, compresslevel=2) as archive:
        for path in sorted(stage.rglob("*")):
            if path.is_file():
                archive.write(path, path.relative_to(a.stage).as_posix())
    candidate.replace(a.output)
    digest = sha(a.output)
    a.output.with_name("CHECKSUMS.sha256").write_text(f"{digest}  {a.output.name}\n", encoding="ascii")
    print(a.output, a.output.stat().st_size, digest)

if __name__ == "__main__":
    main()

