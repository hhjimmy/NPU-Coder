# Build and verify NPU-Coder 0.2.1-alpha

## Requirements

Use PowerShell 7, Python 3.14, a JDK with `jar.exe`, a supported JetBrains IDE with its JBR, and a Kotlin compiler compatible with the 262-series JetBrains SDK. The release build used CLion Build 262.10968.176, the Kotlin compiler shipped with IntelliJ IDEA 2026.2 and JDK 23. Runtime smoke tests require Windows x64 and a working Intel AI Boost NPU.

## Build

From the source repository, set the paths to your local installations and your copy of the official offline release ZIP. Verify its digest against the release's `CHECKSUMS.sha256`.

```powershell
$ide = 'C:/path/to/CLion'
$kotlin = 'C:/path/to/IntelliJ-IDEA/plugins/Kotlin/kotlinc/lib'
$jarTool = 'C:/path/to/jdk/bin/jar.exe'
$releaseZip = 'C:/path/to/NPU-Coder-0.2.1-alpha.zip'
$releaseSha = '<SHA-256 from the published CHECKSUMS.sha256>'

./plugin/build.ps1 -Ide $ide -KotlinLib $kotlin -JarTool $jarTool -Output "$PWD/build/plugin"
python package.py --runtime-bundle $releaseZip --runtime-sha256 $releaseSha --jar build/plugin/npucoder.jar --stage build/stage --output dist/phase2.1/NPU-Coder-0.2.1-alpha.zip
python tests/verify_package.py dist/phase2.1/NPU-Coder-0.2.1-alpha.zip MODEL_MANIFEST.json build/plugin/npucoder.jar
```

Choose a new staging directory for each build. The packager reuses the pinned model and third-party runtime from the verified release and compiles the plugin JAR separately using the preceding build command. The package includes the current Python worker and a corresponding source archive. ZIP bytes can vary with compiler output and archive timestamps.

An alternate input path is available to maintainers with the original Phase 0 workspace. Pass `--phase0 <workspace> --python-embed <python-3.14.7-embed-amd64.zip>` instead of the runtime bundle flags. The packager checks the Phase 0 upstream and IR weights, tokenizer, Python archive and dependency versions.

## Local tests

```powershell
$pluginZip = "$PWD/dist/phase2.1/NPU-Coder-0.2.1-alpha.zip"
$payload = "$PWD/build/stage/NPU-Coder/payload"
$runtime = "$payload/python/python.exe"
& $runtime -B tests/streaming_test.py
& $runtime -B tests/adaptive_test.py
python tests/health.py $payload
python tests/scheduler_probe.py $payload "$PWD/build/npu-cache" "$PWD/build/scheduler.json"
./tests/build.ps1 -Ide $ide -KotlinLib $kotlin -JarTool $jarTool -Output "$PWD/build/test-plugin"
./tests/verify_upgrade.ps1 -Ide $ide -Zip $pluginZip -Sandbox "$PWD/build/CLion-Smoke" -TestJar "$PWD/build/test-plugin/npucoder.jar"
```

Run the IDE test in a fresh sandbox. Add `-PreviousInstall <extracted-previous-NPU-Coder-directory>` to exercise the upgrade path. The comparison script `tests/phase21_probe.py` accepts the extracted baseline payload, extracted candidate payload, NPU cache directory, and output JSON path in that order. See the [validation report](PHASE2_1_REPORT.md) for the historical hardware results.

