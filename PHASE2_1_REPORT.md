# NPU-Coder Phase 2.1 交互验收

## 基线和根因

0.2.1-alpha 是首个正式开源版本。本报告比较同机运行的 0.2.0-alpha 与 0.2.1-alpha。

1. 交换函数夹具在 0.2.0 已由模型生成 16 tokens、共三行。Worker 能发送三行，但 provider 每次原生会话只发第一行。其余逻辑须接受后才显示。这是该场景只能预览一行的直接原因。
2. Worker 在首行换行或自然终止之前缓冲文本。独立重测确认后端首 token 和首 IPC 文本是不同指标。Phase 2 历史数字是 329 ms 对 940 ms 的 IPC 首片段变化，分别来自 Phase 1 与 Phase 2。 
3. 短预算路径还曾在首个非空行完成时终止。例如光标位于开放的 `square` 函数中，旧版只给 `x * x;`，新版可继续补上缺失的闭合括号。另一方面，条件分支、循环和普通函数夹具中有多次自然 EOS 只产生一行，长预算不会强制生成更多。 

## 实现

有效解码文本按增量进入 JetBrains 原生灰字 variant。预览可以包含尚未到达行边界的文本。首行确认换行或整个预测有效完成后才允许接受。预算或后缀使未接受尾段失效时，worker 在 IPC 通知裁剪。管道中断和取消与正常 EOS 分别处理，避免把半行误标为可接受。

默认 Tab 绑定的完整接受动作经平台 Editor Action Handler 在本插件会话内转交原生逐行动作。其他 provider 及普通编辑行为沿用原动作和当前 Keymap。平台逐行动作派发原生 partial-accept 事件。局部更新规则以精确的单行截点写入当前文档，并将余量返回同一原生 variant。这样可规避当前 SDK 可能把后续匹配括号也写入文档的默认行为。正常追加和接受沿用原预测 ID、模型任务与快照版本。 

生产路径保留一个冻结模型和一个 worker，沿用 Phase 2 上下文、版本校验、缓存与调度。实验性 L3 继续默认关闭。详细代码 trace 只由独立合成样本 probe 启用；IDE 产品启动时清除该 trace 环境标志。IDE 日志默认不记录建议文本。

## 真机交互证据

最终 ZIP 在 CLion 的干净安装及 0.2.0 原位升级均通过。安装后的 JAR 与发布构建逐字节一致。CLion 默认 Keymap 绑定同一个原生接受动作。测试测得 474 ms 时原生 inlay 显示 `int`，接受动作尚未启用。约 898 ms 首行可接受。1,779 ms 时未接受任何代码，原生会话已有三行文本，另有两个实际块 inlay。截图中的真实文档行号和语法配色共同区分文档与灰字。 [接受前](evidence/phase21-all-three.png) · [第一次 Tab 后](evidence/phase21-after-1.png) · [第二次 Tab 后](evidence/phase21-after-2.png)

| 操作 | 本次写入 | 余量 | 动作耗时 |
|---|---|---|---:|
| Tab 1 | `int temp = a;` | 两行继续可见 | 20.2 ms |
| Tab 2 | `a = b;` | 最后一行继续可见 | 11.8 ms |
| Tab 3 | `b = temp;` | 无 | 11.2 ms |

该次操作共享预测 ID `73adccc7-5d62-4f58-ac8f-baa929ec5250`，只提交一次推理。另一个请求在生成途中接受第一行，后续两行随后显示，仍只提交一次。逐行接受后的撤销重做通过。干净安装还验证了短预算闭合、末尾裁剪和逐行接受。 

同一交换夹具在历史 0.2.0 沙箱的首个原生元素为 1,251 ms，0.2.1 升级沙箱同口径为 385 ms。这是单次 IDE 样本，与表中的 worker 中位数独立。 [旧版单行截图](evidence/phase21-baseline-preview.png)

## 性能数据

对比使用冻结的 0.2.0 worker 和相同模型、tokenizer、NPU 及编译缓存。测试报告分别标记 worker IPC、IDE 实际 inlay 和接受操作的起止边界。原生操作测试走实际 Keymap 对应的 Action System 动作，脚本通过原生文档和 inlay 检查结果。

10 个夹具各运行 3 次。以下为各阶段 30 次请求的中位数。表内 worker 延迟不含 IDE 防抖和渲染。 [原始数据](evidence/phase21-final-comparative.json)

| 指标 | 0.2.0 | 0.2.1 |
|---|---:|---:|
| 后端首 token | 214 ms | 224 ms |
| 首 IPC 片段 | 592 ms | 227 ms |
| 首个可逐行接受的 IPC 边界 | 591 ms | 674 ms |
| 完整 IPC 请求 | 604 ms | 743 ms |
| 后端解码 | 10.87 tok/s | 9.20 tok/s |
| 单请求 worker CPU 时间 | 39.1 ms | 31.3 ms |
| worker RSS | 1,889 MiB | 1,887 MiB |

首 IPC 中位数缩短约 365 ms。首个可接受行和完整请求的合并中位数较慢。部分短夹具的终止规则和输出长度已改变，短样本的解码结果也受运行阶段影响。交换夹具两版均为 16 tokens，首 IPC 中位数为 673→231 ms，首个可接受的 IPC 边界为 672→708 ms。对照只用于该机小样本，不估计实际用户长时性能。

## 长度与过滤

沿用 16、32、64 的预算档位，完成首行与终止生成解耦。保留 EOS、FIM 特殊 token、右侧重叠、重复语句和重复块、结构闭合、超时及取消。短预算允许跨行，闭合当前块即停止无关续写。无法确认的重复前缀可短暂等待后续 token 以确认，单次接受仍只写入一行。实际 raw、过滤结果、IPC 增量与裁剪存档于合成夹具结果。模型明确发出 EOS 时单列为 `eos`，原生运行时结束但停止 token 未暴露时记录为 `backend_end`。

| 场景 | 输入 / 预算 | 旧版输出 | 新版输出 |
|---|---|---|---|
| 多行交换 | 18 / 64 | 16 tokens、3 行，IDE 首次展示 1 行 | 16 tokens、3 行、EOS，IDE 首次接受前可见 3 行 |
| 开放函数尾部 | 12 / 16 | 4 tokens、1 行，首行停机 | 5 tokens、2 行，闭合块停机 |
| 开放 lambda 尾部 | 17 / 16 | 2 tokens、1 行，首行停机 | 4 tokens、2 行，闭合块停机 |
| 中文注释及 Unicode FIM | 25 / 16 | 4 tokens、1 行，后缀保护 | 4 tokens、1 行，后缀保护 |
| 循环续写 | 45 / 64 | 6 tokens、1 行 | 6 tokens、1 行、EOS。模型在夹具中给出 `total += *a;`，逻辑质量仍有限 |

## 兼容性和边界

CLion build 262.10968.176 为本轮实际编辑器环境。PyCharm 262.8665.309 与 IntelliJ IDEA 262.8665.258 分别以自身 SDK 编译，61 个 class 与 CLion 字节一致，两款产品的图形运行未测试。CLion 已通过普通 Tab、Shift+Tab、编辑器 lookup、Live Templates、自动括号、Undo/Redo、前缀匹配和冲突、未保存依赖变化、过期预测与在途 worker 恢复。项目 token 缓存隔离、清理及语义竞争的前台优先由真实 worker 回归验证。Unicode 和中英文 FIM 由真实 worker 验证，LF/CRLF 由状态单测验证。六项 Python 单测及损坏模型拒绝启动均通过。停用后重启未启动 worker，沙箱已关闭。 第三方 AI 插件同时出现建议、多光标完整回归、长时间 UI 帧率和实际用户接受率未测。

## 产物

`NPU-Coder-0.2.1-alpha.zip`。正式开源版增加了 AGPL 许可及对应源码归档，版本号、模型和运行时版本沿用已验证的 0.2.1-alpha。从 **Settings → Plugins → Install Plugin from Disk** 选择 ZIP 后重启。插件沿用 ID `local.npucoder` 和原有本地 NPU 运行时。 [复现步骤](REPRODUCTION.md) · [架构](PHASE2_ARCHITECTURE.md)

