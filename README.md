<div align="center">

# Songyan for Android (松烟)

**A customizable RIME keyboard for Android.**

[![CI](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml/badge.svg)](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Suzukaa-a/songyan-android?include_prereleases)](https://github.com/Suzukaa-a/songyan-android/releases)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)

English · [简体中文](README.zh-CN.md)

<br>

<img src=".github/screenshots/appearances.png" width="760" alt="Songyan for Android appearances">

</div>

## Overview

| Area | What's included |
| --- | --- |
| **Engine & Schemes** | Built on [RIME](https://rime.im). One-tap install for **Songyan Pinyin** (Full Pinyin, Xiaohe, Ziranma, Microsoft Double Pinyin) plus any third-party RIME scheme (rime-ice, wanxiang, Zhuyin, Cangjie, Quick, Jyutping, Japanese, Lua scripts, `custom.yaml`). |
| **On-Device Models** | Local CPU inference for `.sygr` grammar models and `.sylm` language models (whole-sentence reranking, typo recovery, next-word prediction). Also supports `.gram` models. |
| **Key Folding** | Automatically folds any 26-key RIME scheme onto **9, 14, or 18 keys** with shared dictionaries and user learning. |
| **Layout & Theme Editor** | Edit every key, built-in page (including live 123 numpad preview), 9/14/18-key code grouping, split cut points, toolbar, Material You dynamic color, and real-time draggable keyboard height. JSON layout and theme files are shared with [Songyan for iOS](https://github.com/Suzukaa-a/songyan-ios). |
| **Typing & Extensions** | 26-key glide typing (Songyan Pinyin), local English word memory, rich-media clipboard history (images/GIFs/videos), phrases, emoji, JavaScript scripts, voice scripts, and third-party app extensions. |

## Songyan Pinyin & On-Device Models

**Songyan Pinyin** sits at the top of onboarding and the recommended scheme list for one-tap installation.

- **Model tiers:** Downloadable on demand in **Songyan Pinyin Settings** (**Off / Light / Balance / Aggressive**) with a separate **Next-word prediction** toggle. Custom `.sygr`, `.gram`, and `.sylm` files can also be imported from local storage or URLs.
- **Scheme options:** Simplified / Traditional (standard, Taiwan, Hong Kong), Cantonese lexicon toggle, mixed Chinese-English input, emoji & kaomoji, punctuation styles, and date/time shortcuts. Settings are written to `songyan_app_settings.yaml`, leaving hand-edited `*.custom.yaml` untouched.
- **User dictionary:** Export, back up, and merge learned RIME user dictionaries across updates.

## Layouts, Folding & Customization

<p align="center">
  <img src=".github/screenshots/keyboard-9.png" width="250" alt="9-key layout">
  &nbsp;
  <img src=".github/screenshots/keyboard-18.png" width="250" alt="18-key layout">
  &nbsp;
  <img src=".github/screenshots/layout-editor.png" width="250" alt="Layout editor">
</p>

- **Direct editing & full preview:** Edit built-in layouts and pages directly (with one-tap reset to defaults). The 123 numpad editor previews the full grid, side rails, and bottom row together — tap any key in the preview to edit it.
- **Custom multi-key codes:** Define which letters share each key on 9, 14, and 18-key layouts directly in the editor.
- **Keyboard height & bottom gap:** Drag the preview handle or slider (`80%–125%`) in **Input Options** to adjust height continuously; quick-settings height changes resize the live keyboard immediately. Automatic bottom gap adapts to full-screen gesture navigation.
- **Large & foldable screens:** Splits into two halves past your width threshold with configurable per-row cut points, center gap, alignment, side margins, key spacing, and font scaling. Phones include one-handed mode.

<p align="center">
  <img src=".github/screenshots/split-26.png" width="780" alt="Split 26-key layout on a large screen">
</p>

- **Appearances:** Material You wallpaper color extraction, built-in themes, or custom JSON themes from the [web theme editor](https://suzukaa-a.github.io/songyan-themes/), shared with iOS.

## Typing, Clipboard & Extensions

- **Glide typing:** Optional 26-key swipe input for Songyan Pinyin (Full Pinyin, Double Pinyin, and English).
- **English memory:** Learns completed English words and English words committed in Chinese mode locally (disabled in password and `IME_FLAG_NO_PERSONALIZED_LEARNING` fields).
- **Clipboard, phrases & emoji:** Opt-in clipboard history (10–200 items, including quick-paste for images, GIFs, and videos), phrases, symbol library, and emoji panel.
- **Scripts, voice & extensions:** Add JavaScript snippets with preview and undo; bind a voice script to the microphone key; install standalone apps via **Settings → Extensions** for text tools, voice input, or custom panels.

## Install

Requires **Android 11+**.

1. Download an APK from [GitHub Releases](https://github.com/Suzukaa-a/songyan-android/releases): `arm64-v8a` fits most modern devices; `universal` covers all supported ABIs.
2. Open Songyan and follow the setup guide to pick an input scheme and enable the keyboard in **Settings → System → Keyboard → On-screen keyboard** (path varies by OEM).

## Privacy

The RIME engine, `.sygr` / `.sylm` models, and learned dictionaries run locally on device. The keyboard service makes no network requests; network access only happens when you download or import schemes, dictionaries, or models in Settings, or when you run a JavaScript script you added (restricted to declared hosts or addresses you enter). Password fields and `IME_FLAG_NO_PERSONALIZED_LEARNING` fields disable learning and clipboard capture.

<details>
<summary>Full privacy policy</summary>

- **Local storage:** Learned words, phrases, clipboard history (off by default), settings, layouts, appearances, and RIME configs live in app-private storage and are removed on uninstall.
- **Network requests:** Downloads in Settings go directly to the file host (e.g. GitHub, Hugging Face). Scripts send only the text they operate on to declared hosts or addresses you configure (plain `http` is restricted to localhost / LAN).
- **Voice input:** Records audio only while the microphone button is active with a voice script selected, hands the temporary file to that script, and deletes it afterward.
- **Extensions:** Separate apps installed by you; Android manages their permissions.
- **Android backup:** When enabled on the device, system backup includes learned words, phrases, settings, layouts, appearances, and RIME configs, excluding clipboard history.
- **Permissions:** Internet / network state for user-initiated downloads and scripts; microphone for voice input; foreground service and notification while preparing a scheme; vibration for key haptics.

</details>

## Build from Source

```bash
./gradlew assembleDebug                  # APK in app/build/outputs/apk/debug/
scripts/install-debug.sh --enable-ime    # install on a connected device and enable Songyan
```

- [CONTRIBUTING.md](CONTRIBUTING.md) — toolchain, checks, and rules
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module map and data flow
- [SECURITY.md](SECURITY.md) — reporting security issues

## License

Copyright © 2026 Suzukaa-a. [GPL-3.0-only](LICENSE). Third-party licenses are listed under **Settings → About → Open Source Licenses**.
