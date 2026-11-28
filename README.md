# NPU-Coder · 0.2.1-alpha

**Forever Free. No Account. No Cloud Inference. No Distractions.**

NPU-Coder 在 JetBrains IDE 中提供原生灰色行内补全。模型生成时逐步显示已生成的代码。多行建议可以在接受前完整预览。默认每次按 **Tab** 接受一行，余下灰字继续显示。没有可接受的行时，Tab 由 IDE 照常处理。

## 安装

需要 Windows x64、Intel AI Boost NPU 及可用驱动。在 **Settings → Plugins → Install Plugin from Disk** 选择 `NPU-Coder-0.2.1-alpha.zip`，按提示重启。已有版本可以使用相同方式升级。模型与运行时随包附带，首次编译可能需要较长时间。

CLion 2026.2.3.1 已进行真实 NPU 沙箱验证。PyCharm 2026.2 和 IntelliJ IDEA 2026.2 的验证范围见报告。插件适配 262 系列平台，最低 build 为 262.8665。 [验证报告](PHASE2_1_REPORT.md)

## 本地运行

固定使用 Qwen2.5-Coder-0.5B Base 的 INT4 SYM G128 混合量化版本。模型计算在 Intel NPU 上运行，代码通过本机私有进程管道传递。插件无账号、遥测、自定义设置页或云推理。

未完成的片段可以先显示。形成完整行或确认生成结束后才能接受。小模型仍可能提供不完整或错误的代码。多个 IDE 进程可各自加载一份模型。

这是 NPU-Coder 的首个正式开源版本。项目自研源码采用 [AGPL-3.0-only](LICENSE)，模型和运行时组件沿用各自的许可证。 [许可范围](LICENSING.md) · [第三方声明](THIRD_PARTY.md) · [构建与验证](REPRODUCTION.md) · [版本记录](CHANGELOG.md)

