<div align="center">

# 松烟 Android 版

**基于 RIME 的 Android 可定制输入法。**

[![CI](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml/badge.svg)](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Suzukaa-a/songyan-android?include_prereleases)](https://github.com/Suzukaa-a/songyan-android/releases)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)

[English](README.md) · 简体中文

<br>

<img src=".github/screenshots/appearances.png" width="760" alt="松烟 Android 版键盘外观">

</div>

## 概览

| 模块 | 说明 |
| --- | --- |
| **引擎与方案** | 基于 [RIME](https://rime.im)。支持一键安装**松烟拼音**（全拼、小鹤、自然码、微软双拼），也支持导入任意第三方 RIME 方案（雾凇拼音、万象拼音、注音、仓颉、速成、粤拼、日语、Lua 脚本与 `custom.yaml`）。 |
| **端侧模型** | 本地 CPU 推理 `.sygr` 语法模型与 `.sylm` 语言模型，用于整句重排、错拼纠错与上屏联想；同时兼容 `.gram` 模型。 |
| **多键折叠** | 任意 26 键 RIME 方案可直接折叠成 **9 键、14 键或 18 键**，共享同一份词库与用户词典。 |
| **布局与外观** | 每个键、内置页面（含数字九宫格完整预览）、9/14/18 键编码分组、拆分切点、工具栏均可编辑，支持 Material You 动态取色与实时拖动调节键盘高度。布局与外观 JSON 与 [松烟 iOS 版](https://github.com/Suzukaa-a/songyan-ios) 通用。 |
| **输入与扩展** | 26 键滑行输入（松烟拼音）、本地英文词记忆、剪贴板富媒体（图片 / 动图 / 视频）快捷粘贴、常用语、表情、JavaScript 脚本、语音脚本与第三方扩展。 |

## 松烟拼音与端侧模型

**松烟拼音**位于初次引导与推荐列表首位，点按即可下载安装。

- **模型档位：** 在「松烟拼音设置」中按需下载，提供「关闭 / 轻量 / 均衡 / 激进」四档，以及独立的「上屏联想预测」开关；也支持从本地文件或链接导入自定义 `.sygr`、`.gram`、`.sylm` 模型。
- **方案设置：** 支持简繁输出（简体、繁体、台湾、香港）、粤语词库开关、中英混输、表情与颜文字、标点样式和日期时间快捷输入。配置写入 `songyan_app_settings.yaml`，不修改手写的 `*.custom.yaml`。
- **用户词典：** 支持导出、备份与合并 RIME 用户词典。

## 布局、折叠与外观

<p align="center">
  <img src=".github/screenshots/keyboard-9.png" width="250" alt="九键键盘">
  &nbsp;
  <img src=".github/screenshots/keyboard-18.png" width="250" alt="18 键键盘">
  &nbsp;
  <img src=".github/screenshots/layout-editor.png" width="250" alt="布局编辑器">
</p>

- **直接编辑与完整预览：** 键盘布局和页面库中的内置预设都可以直接点开修改，并支持一键恢复默认；编辑 123 数字九宫格时直接展示包含左右侧栏、中间九宫格和底栏的完整预览，点按按键即可编辑。
- **自定义编码分组：** 9 键、14 键、18 键可在编辑器中自定义每个键对应的字母编码。
- **实时调节键盘高度与底部留白：** 在「输入选项」中上下拖动预览顶部或滑块（`80%–125%`）连续调整键盘高度；键盘内快捷设置调整高度也会立即生效。底部留白默认自动适配全面屏手势。
- **大屏与折叠屏：** 宽度超过阈值自动拆成左右两半，每行拆分位置、中间间距、对齐方式、两侧留白、按键间距与字号缩放均可单独设置；手机端支持单手模式。

<p align="center">
  <img src=".github/screenshots/split-26.png" width="780" alt="大屏拆分 26 键">
</p>

- **键盘外观：** 支持跟随壁纸的 Material You 动态取色、内置主题，也可用[网页外观编辑器](https://suzukaa-a.github.io/songyan-themes/)制作并导入 JSON，与 iOS 版通用。

## 输入、剪贴板与扩展

- **滑行输入：** 使用松烟拼音时，可在「输入选项」中开启 26 键连滑输入（支持全拼、双拼与英文）。
- **英文词记忆：** 本地记录英文模式输入的词，以及中文模式下主动点选或按 Enter 上屏的英文词（密码框与关闭个性化学习的输入框不记录）。
- **剪贴板、常用语与表情：** 剪贴板历史默认关闭，开启后可设置 10–200 条上限并支持图片、动图、视频快捷粘贴；内置常用语、符号库与表情面板。
- **脚本、语音与扩展：** 添加 JavaScript 脚本扩展键盘能力（先预览再替换或插入，支持撤销）；绑定语音脚本到麦克风按钮；安装支持松烟的独立应用后可在「设置 → 扩展」中启用自定义工具、语音输入或面板。

## 安装

需要 **Android 11+**。

1. 从 [GitHub Releases](https://github.com/Suzukaa-a/songyan-android/releases) 下载 APK：`arm64-v8a` 体积更小，适合绝大多数近年的手机；`universal` 兼容全部架构。
2. 打开松烟，按引导选择输入方案，并在系统「设置 → 系统 → 键盘 → 屏幕键盘」中启用松烟（路径因机型而异）。

## 隐私

RIME 引擎、`.sygr` / `.sylm` 模型和用户词典均在本地运行。输入法服务本身不联网；只有你在设置里下载或导入方案、词库、模型，或运行自行添加的 JavaScript 脚本时才会联网（脚本仅能访问声明的域名或你填写的地址）。密码框和标记了 `IME_FLAG_NO_PERSONALIZED_LEARNING` 的输入框会关闭学习与剪贴板记录。

<details>
<summary>隐私政策全文</summary>

- **本地存储：** 用户词典、常用语、剪贴板记录（默认关闭）、设置、布局、外观与 RIME 配置保存在应用私有目录，卸载应用一并删除。
- **网络请求：** 设置里的下载直接访问对应托管站点（如 GitHub、Hugging Face）；脚本仅将待处理文本发往其声明的域名或你填写的地址（明文 `http` 仅限本机或局域网地址）。
- **语音输入：** 仅在选定语音脚本并按下麦克风按钮期间录音，临时音频交给该脚本处理，结束后删除。
- **扩展：** 由你自行安装的独立应用，权限由系统管理。
- **Android 备份：** 系统备份开启时包含用户词典、常用语、设置、布局、外观和 RIME 配置，不包含剪贴板记录。
- **权限说明：** 联网与网络状态用于上述下载与脚本请求；麦克风用于语音输入；前台服务与通知用于准备输入方案；振动用于按键反馈。

</details>

## 从源码构建

```bash
./gradlew assembleDebug                  # APK 位于 app/build/outputs/apk/debug/
scripts/install-debug.sh --enable-ime    # 安装到已连接的设备并启用松烟
```

- [CONTRIBUTING.md](CONTRIBUTING.md) — 工具链、检查命令与规范
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 模块结构与数据流
- [SECURITY.md](SECURITY.md) — 安全问题报告方式

## 许可

Copyright © 2026 Suzukaa-a。[GPL-3.0-only](LICENSE)。第三方许可见应用内「设置 → 关于 → 开源许可」。
