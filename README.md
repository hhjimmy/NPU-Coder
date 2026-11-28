# NPU-Coder

**Forever Free. No Account. No Cloud Inference. No Distractions.**

[English](#english) | [简体中文](#简体中文) | [Français](#français) | [Русский](#русский)

## English

### Why NPU-Coder?

My laptop has an NPU that rarely gets used. So I thought: why not make it do something useful?

NPU-Coder is a small, open-source AI code completion plugin for JetBrains IDEs. It runs locally on Intel NPUs and is designed to fit naturally into your coding workflow.

I built it because I wanted something I would actually enjoy using myself.

### What it does

- Local inference on Intel NPU.
- Real-time, multi-line inline code completion.
- Context-aware suggestions as you type.
- Accept one line at a time with Tab.
- No account, telemetry, or cloud inference.
- No subscription. No usage limits.

NPU-Coder uses Qwen2.5-Coder-0.5B Base with INT4 SYM G128 mixed quantization. The model is small, and that's intentional.

### Installation

**Requirements:**

- Windows x64
- Intel AI Boost NPU with a working driver
- JetBrains IDE, platform version 262 (build 262.8665 or later)

1. Download `NPU-Coder-0.2.1-alpha.zip` from [Releases](../../releases).
2. Open your IDE.
3. Go to **Settings → Plugins → Install Plugin from Disk**.
4. Select the ZIP file and restart the IDE.

The model and runtime are included. The first NPU compilation may take a little longer.

CLion 2026.2.3.1 has been tested on real hardware. PyCharm 2026.2 and IntelliJ IDEA 2026.2 have passed SDK compilation checks, but their graphical runtime behavior has not yet been tested.

### Current status

This is the first public alpha. It needs more testing, and the model is far from perfect.

Feel free to give it a try, share your thoughts, or start a discussion.

### Documentation

- [Architecture](PHASE2_ARCHITECTURE.md)
- [Performance and validation report](PHASE2_1_REPORT.md)
- [Build and reproduction guide](REPRODUCTION.md)
- [Changelog](CHANGELOG.md)

### License

The original source code of NPU-Coder is licensed under [AGPL-3.0-only](LICENSE).

The model and runtime components retain their respective licenses.

See [Licensing](LICENSING.md), [Third-party notices](THIRD_PARTY.md), and [Model manifest](MODEL_MANIFEST.json) for details.

---

## 简体中文

**零账户。零云端。零打扰。**

**永远免费**

### 为什么做 NPU-Coder？

我笔记本里有一块 NPU，天天占用为0%，这家伙不干活。于是我想，为什么不让它干点有用的事情呢？

NPU-Coder 是一个面向 JetBrains IDE 的轻量级开源 AI 代码补全插件。它利用 Intel NPU 在本地进行推理，尽可能自然地融入日常编程过程。

开发它的原因很简单：我想做一个自己也愿意每天使用的工具。

### 功能

- Intel NPU 本地推理。
- 实时多行流式代码补全。
- 基于代码上下文的预测。
- 使用 Tab 逐行接受建议。
- 无账户、无遥测、无云端推理。
- 无订阅、无使用次数限制。

模型采用 Qwen2.5-Coder-0.5B Base，使用 INT4 SYM G128 混合量化。选择小模型是有意为之。

### 安装

**环境要求：**

- Windows x64
- Intel AI Boost NPU 及可用驱动
- JetBrains 262 系列 IDE（最低 build 262.8665）

1. 从 [Releases](../../releases) 下载 `NPU-Coder-0.2.1-alpha.zip`。
2. 打开 IDE。
3. 进入 **Settings → Plugins → Install Plugin from Disk**。
4. 选择 ZIP 文件并重启 IDE。

安装包已包含模型和运行时，首次 NPU 编译可能需要较长时间。

CLion 2026.2.3.1 已通过真机验证。PyCharm 2026.2 和 IntelliJ IDEA 2026.2 已通过 SDK 编译检查，但尚未进行图形界面运行测试。

### 当前状态

这是第一个公开 Alpha 版本，仍需要更多测试，模型也远不够完善。

欢迎体验、分享想法和参与讨论。

### 文档与许可证

- [项目架构](PHASE2_ARCHITECTURE.md)
- [性能与验证报告](PHASE2_1_REPORT.md)
- [构建与复现指南](REPRODUCTION.md)
- [版本记录](CHANGELOG.md)

项目自研源码采用 [AGPL-3.0-only](LICENSE) 许可证。模型及运行时组件沿用各自的许可证。

详见[许可范围](LICENSING.md)、[第三方声明](THIRD_PARTY.md)及[模型清单](MODEL_MANIFEST.json)。

---

## Français

**Gratuit pour toujours. Sans compte. Sans inférence dans le cloud. Sans distraction.**

### Pourquoi NPU-Coder ?

Mon ordinateur portable possède un NPU que j'utilise rarement. Je me suis donc demandé : pourquoi ne pas lui trouver une utilité ?

NPU-Coder est un plugin open source et léger de complétion de code pour les IDE JetBrains. Il fonctionne localement sur les NPU Intel et s'intègre naturellement au travail quotidien de programmation.

Je l'ai créé avant tout parce que je voulais un outil que j'aurais moi-même plaisir à utiliser.

### Fonctionnalités

- Inférence locale sur NPU Intel.
- Complétion de code multiligne en temps réel.
- Suggestions tenant compte du contexte du code.
- Validation ligne par ligne avec la touche Tab.
- Aucun compte, aucune télémétrie, aucune inférence dans le cloud.
- Aucun abonnement ni limite d'utilisation.

NPU-Coder utilise Qwen2.5-Coder-0.5B Base avec une quantification mixte INT4 SYM G128. Le choix d'un petit modèle est volontaire.

### Installation

**Configuration requise :**

- Windows x64
- NPU Intel AI Boost avec un pilote fonctionnel
- IDE JetBrains, plateforme 262 (build 262.8665 ou ultérieur)

1. Téléchargez `NPU-Coder-0.2.1-alpha.zip` depuis [Releases](../../releases).
2. Ouvrez votre IDE.
3. Accédez à **Settings → Plugins → Install Plugin from Disk**.
4. Sélectionnez le fichier ZIP et redémarrez l'IDE.

Le modèle et l'environnement d'exécution sont inclus. La première compilation pour le NPU peut prendre un peu plus de temps.

CLion 2026.2.3.1 a été testé sur du matériel réel. PyCharm 2026.2 et IntelliJ IDEA 2026.2 ont passé les vérifications de compilation avec leurs SDK respectifs, mais leur fonctionnement en interface graphique n'a pas encore été testé.

### État actuel

C'est la première version alpha publique. Elle nécessite encore des tests, et le modèle est loin d'être parfait.

N'hésitez pas à l'essayer, à partager vos idées ou à en discuter.

### Documentation et licence

- [Architecture](PHASE2_ARCHITECTURE.md)
- [Rapport de performances et de validation](PHASE2_1_REPORT.md)
- [Guide de compilation et de reproduction](REPRODUCTION.md)
- [Historique des versions](CHANGELOG.md)

Le code source original de NPU-Coder est distribué sous licence [AGPL-3.0-only](LICENSE).

Le modèle et les composants d'exécution conservent leurs licences respectives.

Voir [Licences](LICENSING.md), [Composants tiers](THIRD_PARTY.md) et [Manifeste du modèle](MODEL_MANIFEST.json).

---

## Русский

**Бесплатно навсегда. Без аккаунта. Без облачного инференса. Без лишних отвлечений.**

### Зачем нужен NPU-Coder?

В моём ноутбуке есть NPU, который почти всегда простаивает. Вот я и подумал: почему бы не найти ему полезное применение?

NPU-Coder — это легковесный плагин с открытым исходным кодом для автодополнения кода в IDE JetBrains. Он использует Intel NPU для локальной работы модели и естественно вписывается в повседневный процесс программирования.

Я создал его прежде всего потому, что хотел получить инструмент, которым мне самому было бы приятно пользоваться.

### Возможности

- Локальный инференс на Intel NPU.
- Потоковое многострочное автодополнение в реальном времени.
- Предложения с учётом контекста кода.
- Принятие предложений построчно клавишей Tab.
- Без аккаунта, телеметрии и облачного инференса.
- Без подписки и ограничений на использование.

NPU-Coder использует модель Qwen2.5-Coder-0.5B Base со смешанной квантизацией INT4 SYM G128. Небольшой размер модели — осознанный выбор.

### Установка

**Системные требования:**

- Windows x64
- Intel AI Boost NPU с рабочим драйвером
- IDE JetBrains на платформе 262 (сборка 262.8665 или новее)

1. Скачайте `NPU-Coder-0.2.1-alpha.zip` из раздела [Releases](../../releases).
2. Откройте IDE.
3. Перейдите в **Settings → Plugins → Install Plugin from Disk**.
4. Выберите ZIP-файл и перезапустите IDE.

Модель и среда выполнения уже включены в установочный пакет. Первая компиляция модели для NPU может занять некоторое время.

CLion 2026.2.3.1 протестирован на реальном оборудовании. PyCharm 2026.2 и IntelliJ IDEA 2026.2 прошли проверку компиляции с соответствующими SDK, однако работа в графическом интерфейсе пока не тестировалась.

### Текущее состояние

Это первая публичная альфа-версия. Необходимо дальнейшее тестирование, а модель пока далека от совершенства.

Буду рад, если вы попробуете плагин, поделитесь своими мыслями или присоединитесь к обсуждению.

### Документация и лицензия

- [Архитектура](PHASE2_ARCHITECTURE.md)
- [Отчёт о производительности и тестировании](PHASE2_1_REPORT.md)
- [Сборка и воспроизведение результатов](REPRODUCTION.md)
- [История изменений](CHANGELOG.md)

Оригинальный исходный код NPU-Coder распространяется под лицензией [AGPL-3.0-only](LICENSE).

Модель и компоненты среды выполнения сохраняют собственные лицензии.

Подробнее: [Лицензирование](LICENSING.md), [Сторонние компоненты](THIRD_PARTY.md) и [Манифест модели](MODEL_MANIFEST.json).

---

**Made for people who just want to code.**
