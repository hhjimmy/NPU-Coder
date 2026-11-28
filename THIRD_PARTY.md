# Third-party notices

The NPU-Coder project license is described in [LICENSING.md](LICENSING.md). The offline ZIP includes these separately licensed components. Paths in this table are relative to the `NPU-Coder/` directory in the plugin ZIP.

| Component | Version or revision | License and location |
|---|---|---|
| Qwen2.5-Coder-0.5B Base, tokenizer and OpenVINO IR | `8123ea2e9354afb7ffcc6c8641d1b2f5ecf18301` | Apache-2.0. See `payload/model/LICENSE`. The model was converted to OpenVINO IR with INT4 SYM G128 mixed quantization. The upstream files and converted assets are identified in the manifest. |
| CPython Windows x64 embeddable distribution | 3.14.7 | PSF License and bundled component terms. See `payload/python/LICENSE.txt`. |
| OpenVINO | 2026.4.1 | Apache-2.0 plus component notices, including oneTBB and oneDNN. See `openvino-2026.4.1.dist-info/licenses/`. |
| OpenVINO GenAI, Tokenizers, Telemetry | 2026.4.1.0, 2026.4.1.0, 2025.2.0 | Apache-2.0. See each wheel's `.dist-info/LICENSE`. |
| NumPy and bundled native libraries | 2.4.6 | NumPy and its bundled libraries have separate terms. See `numpy-2.4.6.dist-info/licenses/`, including the notices for OpenBLAS, LAPACK and GCC runtimes with the GCC Runtime Library Exception. |
| packaging | 26.4 | Apache-2.0 or BSD-2-Clause. See `packaging-26.4.dist-info/licenses/`. |
| psutil | 7.2.2 | BSD-3-Clause. See `psutil-7.2.2.dist-info/LICENSE`. |

Wheel paths in the last five rows are under `payload/python/packages/`. Original notices remain with the respective files.

Upstream model and source locations are listed below. For components bundled within a wheel, consult that wheel's notices for its component-specific source locations and terms.

- [Qwen model at the pinned revision](https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B/tree/8123ea2e9354afb7ffcc6c8641d1b2f5ecf18301)
- [CPython](https://www.python.org/downloads/release/python-3147/)
- [OpenVINO](https://github.com/openvinotoolkit/openvino), [GenAI](https://github.com/openvinotoolkit/openvino.genai), [Tokenizers](https://github.com/openvinotoolkit/openvino_tokenizers), [Telemetry](https://github.com/openvinotoolkit/openvino-telemetry)
- [NumPy](https://github.com/numpy/numpy), [OpenBLAS](https://github.com/OpenMathLib/OpenBLAS), [GCC runtime sources](https://gcc.gnu.org/git/), [packaging](https://github.com/pypa/packaging), [psutil](https://github.com/giampaolo/psutil)

JetBrains distributes the IntelliJ Platform, IDE libraries, JBR and Kotlin tooling with the IDE. The plugin archive uses the installed IDE at runtime and carries none of those SDK files.

