<div align="center">

# 松烟 Android 版

**基于 RIME 的 Android 可定制输入法。**

[![CI](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml/badge.svg)](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Suzukaa-a/songyan-android?include_prereleases)](https://github.com/Suzukaa-a/songyan-android/releases)
[![Telegram](https://img.shields.io/badge/Telegram-Group-26A5E4)](https://t.me/+scK7ZgnDB7hjYTk1)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)

[English](README.md) · 简体中文

<br>

<img src=".github/screenshots/hero.png" width="820" alt="松烟 Android 版 — 松烟拼音设置、26 键打字与布局编辑器">

</div>

## 概览

| 模块 | 说明 |
| --- | --- |
| **引擎与方案** | 基于 [RIME](https://rime.im)。支持一键安装与更新**松烟拼音**（全拼、小鹤、自然码、微软双拼），也支持导入任意第三方 RIME 方案（雾凇拼音、万象拼音、注音、仓颉、速成、粤拼、日语、Lua 脚本与 `custom.yaml`）。 |
| **端侧模型与纠错** | 本地 CPU 推理 `.sygr` 语法模型与 `.sylm` 语言模型，用于整句重排、错键纠正与上屏联想，同时兼容 `.gram` 模型；使用松烟拼音 26 键时，即使关闭语言模型也能结合落点自动纠正邻键误触。 |
| **多键折叠** | 任意 26 键 RIME 方案可直接折叠成 **9 键、14 键或 18 键**，共享同一份词库与用户词典，并支持中英混输。 |
| **布局、尺寸与外观** | 每个键、内置页面（含数字九宫格完整预览）、9/14/18 键编码分组、拆分切点、工具栏与自定义字体均可编辑；支持 Material You 动态取色、键盘高度实时拖动（`50%–150%`）与单手宽度实时拖动。布局与外观 JSON 与 [松烟 iOS 版](https://github.com/Suzukaa-a/songyan-ios) 通用。 |
| **输入与扩展** | 多布局滑行输入（松烟拼音）、本地英文词记忆、渐进加速左滑删除选字、上屏后提示撤销、剪贴板富媒体（图片 / 动图 / 视频）快捷粘贴、实体键盘、离线语音输入、JavaScript 脚本与第三方扩展。 |

## 松烟拼音、词库与端侧模型

<p align="center">
  <img src=".github/screenshots/lm-demo.webp" width="820" alt="松烟拼音与端侧语言模型演示 — 热词长句、冷门科技术语与生僻字整句重排">
</p>

**松烟拼音**位于初次引导与推荐列表首位，点按即可下载安装；有新版本时首页也会提示一键更新。

- **模型档位：** 在「松烟拼音设置」中按需下载，提供「关闭 / 轻量 / 均衡 / 激进」四档，以及独立的「上屏联想预测」开关；也支持从本地文件或链接导入自定义 `.sygr`、`.gram`、`.sylm` 模型。
- **热词库与自定义词库：** 在「词库」中管理「松烟拼音热词库」（支持手动更新、停用及默认关闭的后台自动同步）与自定义词库；支持导出、备份与合并 RIME 用户词典。
- **方案设置：** 支持简繁输出（简体、繁体、台湾、香港）、粤语词库开关、中英混输、表情与颜文字、标点样式和日期时间快捷输入。配置写入 `songyan_app_settings.yaml`，不修改手写的 `*.custom.yaml`。

## 布局、折叠与外观

<p align="center">
  <img src=".github/screenshots/layouts.png" width="820" alt="9 键、14 键与 18 键多键折叠">
</p>

- **直接编辑与自定义编码：** 键盘布局和页面库中的内置预设都可以直接点开修改并一键恢复默认；编辑 123 数字九宫格时展示包含左右侧栏、中间九宫格和底栏的完整预览。9 键、14 键、18 键可在编辑器中自定义每个键对应的字母编码。
- **实时调节高度、留白与单手宽度：** 键盘高度支持 **`50%–150%`** 连续调节，既可在「输入选项」拖动预览，也能在键盘快捷设置里直接上下拖动键盘顶部实时缩放；底部留白默认自动适配全面屏手势（手动最高 `96 dp`）。单手模式可直接拖动侧边空白区实时调整宽度，字号随宽度同步缩放。
- **大屏与折叠屏：** 宽度超过阈值自动拆成左右两半，每行拆分位置、中间间距、对齐方式、整体两侧留白、按键间距与字号缩放均可单独设置。

<p align="center">
  <img src=".github/screenshots/split-26.png" width="820" alt="大屏拆分 26 键">
</p>

- **键盘外观与字体：** 支持跟随壁纸的 Material You 动态取色、内置主题、JSON 文件导入/导出，以及通过剪贴板「粘贴外观 JSON」/「复制 JSON」分享（与 iOS 版通用）。支持分别导入并设置候选栏与按键字体。

<p align="center">
  <img src=".github/screenshots/appearances.png" width="820" alt="松烟 Android 版键盘外观">
</p>

## 输入、手势与扩展

- **滑行输入：** 使用松烟拼音时，可在「输入选项」中开启连滑输入，支持 **26 键、18 键、14 键与自定义字母布局**（含 9 键切出的英文页；支持全拼、小鹤 / 自然码 / 微软双拼与英文），边滑边出候选，连续拼写并支持按退格键逐笔撤销。
- **智能纠错与英文词记忆：** 使用松烟拼音 26 键时，即使未开启语言模型也能结合按键落点纠正邻键误触（支持 `-ian`/`-ain` 换位与自然码、微软双拼）；英文模式拼错单词时候选栏会提供相近拼写建议。本地记忆英文模式下输入的完整词及中文模式下确认的英文词（密码框与关闭个性化学习的输入框不记录）。
- **手势与撤销：** 支持空格拖动移光标、渐进加速的「左滑删除键选择文字」、可选「上滑删除键清空输入」，以及可选「上屏后提示撤销」（点按即可撤回刚上屏的中文词句并恢复原拼音）。
- **剪贴板、常用语与实体键盘：** 剪贴板历史默认关闭，开启后可设 10–200 条上限并支持图片、动图、视频快捷粘贴；内置常用语、符号库与表情面板；支持蓝牙等实体键盘通过当前输入方案打字（含候选栏与 F4 方案选单）。
- **离线语音输入**　在「语音输入」里打开「离线识别」，下载模型（约 694 MB）或导入 ZIP 文件，并允许使用麦克风。按住工具栏的麦克风说话，松开后可以直接上屏或先校对。下滑取消，上滑保持听写。

<p align="center">
  <img src=".github/screenshots/voice-demo.webp" width="820" alt="离线语音输入演示 — 松开直接上屏，或先校对改词再上屏">
</p>

- **脚本与扩展**　添加 JavaScript 脚本后，可以预览结果，再替换或插入文字。你也可以安装基于 [`:addon-api`](addon-api/README.md)（Apache-2.0）开发的扩展，在「设置 → 扩展」中启用文字工具、语音输入或自定义面板。

## 安装

需要 **Android 11+**。

1. 从 [GitHub Releases](https://github.com/Suzukaa-a/songyan-android/releases) 下载 APK：`arm64-v8a` 体积更小，适合绝大多数近年的手机；`universal` 兼容全部架构。
2. 打开松烟，按引导选择输入方案，并在系统「设置 → 系统 → 键盘 → 屏幕键盘」中启用松烟（路径因机型而异）。

## 隐私

RIME 引擎、`.sygr` / `.sylm` 模型和用户词典均在本地运行。输入法服务本身不联网；只有你在设置里下载或导入方案、词库、模型，或运行自行添加的 JavaScript 脚本时才会联网（脚本仅能访问声明的域名或你填写的地址）。密码框和标记了 `IME_FLAG_NO_PERSONALIZED_LEARNING` 的输入框会关闭学习、上屏撤销提示与剪贴板记录。

<details>
<summary>隐私政策全文</summary>

- **本地存储：** 用户词典、常用语、剪贴板记录（默认关闭）、设置、布局、外观与 RIME 配置保存在应用私有目录，卸载应用一并删除。
- **网络请求**　设置里的下载直接访问文件托管站点，如 GitHub 和 Hugging Face。脚本可向声明的域名或你填写的地址发送输入内容。明文 `http` 仅限这台设备或局域网地址。
- **语音输入**　选择离线模型时，松烟在设备上识别，录音只存放在内存里。选择语音脚本时，松烟把录音交给脚本。选择扩展时，扩展负责录音和识别。
- **扩展：** 由你自行安装的独立应用，权限由系统管理。
- **Android 备份：** 系统备份开启时包含用户词典、常用语、设置、布局、外观和 RIME 配置，不包含剪贴板记录。
- **权限说明：** 联网与网络状态用于上述下载与脚本请求；麦克风用于语音输入；前台服务与通知用于准备输入方案；振动用于按键反馈。

</details>

## 松烟生态

| 仓库 | 说明 |
| --- | --- |
| **songyan-android**（本仓库） | 松烟输入法 Android 版 |
| [songyan-ios](https://github.com/Suzukaa-a/songyan-ios) | 松烟输入法 iPhone / iPad 版 |
| [songyan-pinyin](https://github.com/Suzukaa-a/songyan-pinyin) | 松烟拼音与双拼 RIME 输入方案、词库、粤语词表与热词库 |
| [songyan-lm](https://github.com/Suzukaa-a/songyan-lm) | 打字、语法和语音识别模型，端侧推理引擎与 `librime` 插件 |
| [songyan-asr](https://github.com/Suzukaa-a/songyan-asr) | 松烟键盘的离线语音后处理（标点、数字格式、去掉重复的词） |

## 交流与反馈

- [Telegram 群组](https://t.me/+scK7ZgnDB7hjYTk1)
- [GitHub Issues](https://github.com/Suzukaa-a/songyan-android/issues)

## 从源码构建

```bash
./gradlew assembleDebug                  # APK 位于 app/build/outputs/apk/debug/
scripts/install-debug.sh --enable-ime    # 安装到已连接的设备并启用松烟
```

- [CONTRIBUTING.md](CONTRIBUTING.md) — 工具链、检查命令与规范
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 模块结构与数据流
- [addon-api/README.md](addon-api/README.md) — 外部扩展协议说明（Apache-2.0）
- [SECURITY.md](SECURITY.md) — 安全问题报告方式

## 许可与应用商店上架声明

Copyright © 2026 Suzukaa-a。本项目采用 [GPL-3.0-only](LICENSE) 开源许可（`:addon-api` 采用 Apache-2.0）。第三方许可见应用内「设置 → 关于 → 开源许可」。

- **应用商店上架排他与商标保留（自首次提交起全部版本适用）：** 松烟（Songyan）在各类移动应用商店（包括 Google Play、Apple App Store 及其他应用市场）的官方上架与分发权仅保留给版权持有人（**Suzukaa-a**），除非事先获得书面授权或额外许可例外。依据 GPLv3 第 7(e) 条，GPL-3.0 不授予任何商标、名称、图标或品牌使用权：未经 Suzukaa-a 事先书面许可，任何第三方均不得将本项目自首次提交至今任意版本的构建，使用「**松烟 / Songyan**」名称、应用图标或官方应用标识（`app.songyan.ime`）上架至任何应用商店。
- **授权例外：** 如需申请应用商店上架授权或商业许可例外，请联系版权持有人 Suzukaa-a。
