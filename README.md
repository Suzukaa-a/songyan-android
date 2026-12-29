<div align="center">

# Songyan for Android (松烟)

**A customizable RIME keyboard for Android.**

[![CI](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml/badge.svg)](https://github.com/Suzukaa-a/songyan-android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Suzukaa-a/songyan-android?include_prereleases)](https://github.com/Suzukaa-a/songyan-android/releases)
[![Telegram](https://img.shields.io/badge/Telegram-Group-26A5E4)](https://t.me/+scK7ZgnDB7hjYTk1)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)

English · [简体中文](README.zh-CN.md)

<br>

<img src=".github/screenshots/hero.png" width="820" alt="Songyan for Android — Songyan Pinyin settings, 26-key typing, and layout editor">

</div>

## Overview

| Area | What's included |
| --- | --- |
| **Engine & Schemes** | Built on [RIME](https://rime.im). One-tap install and in-app update prompts for **Songyan Pinyin** (Full Pinyin, Xiaohe, Ziranma, Microsoft Double Pinyin), plus any third-party RIME scheme (rime-ice, wanxiang, Zhuyin, Cangjie, Quick, Jyutping, Japanese, Lua scripts, `custom.yaml`). |
| **On-Device Models & Typo Repair** | Local CPU inference for `.sygr` grammar models and `.sylm` language models (whole-sentence reranking, broken-keystroke typo repair, next-word prediction), plus `.gram` support. 26-key Songyan Pinyin also repairs neighboring-key slips via touch position even without a language model. |
| **Multi-Key Folding** | Automatically folds any 26-key RIME scheme onto **9, 14, or 18 keys** with shared dictionaries, user learning, and mixed Chinese-English input. |
| **Layouts, Sizing & Themes** | Edit every key, built-in page (including live 123 numpad preview), 9/14/18-key code grouping, split cut points, toolbar, custom fonts, Material You dynamic color, live draggable keyboard height (`50%–150%`), and live draggable one-handed width. Layout and appearance JSON files are shared with [Songyan for iOS](https://github.com/Suzukaa-a/songyan-ios). |
| **Typing & Extensions** | Multi-layout glide typing (Songyan Pinyin), local English word memory, progressive delete gestures, post-commit undo, rich-media clipboard (images/GIFs/videos), hardware keyboards, offline dictation, JavaScript, and third-party extensions. |

## Songyan Pinyin, Dictionaries & On-Device Models

<p align="center">
  <img src=".github/screenshots/lm-demo.webp" width="820" alt="Songyan Pinyin and on-device LM demo — hotword long sentences, niche tech terms, and literary whole-sentence reranking">
</p>

**Songyan Pinyin** sits at the top of onboarding and the recommended scheme list for one-tap installation, with in-app update cards when a newer version is available.

- **Model tiers:** Downloadable on demand in **Songyan Pinyin Settings** (**Off / Light / Balanced / Aggressive**) with a separate **Next-word prediction** toggle. Custom `.sygr`, `.gram`, and `.sylm` files can also be imported from local storage or URLs.
- **Dictionaries & hotwords:** Manage **Songyan Pinyin hotwords** (manual refresh, disable toggle, and opt-in background sync) alongside custom dictionaries under **Dictionaries**. Export, back up, and merge learned RIME user dictionaries across updates.
- **Scheme options:** Simplified / Traditional (standard, Taiwan, Hong Kong), Cantonese lexicon toggle, mixed Chinese-English input, emoji & kaomoji, punctuation styles, and date/time shortcuts. Settings are written to `songyan_app_settings.yaml`, leaving hand-edited `*.custom.yaml` untouched.

## Layouts, Folding & Customization

<p align="center">
  <img src=".github/screenshots/layouts.png" width="820" alt="9-key, 14-key, and 18-key folded layouts">
</p>

- **Direct editing & custom key codes:** Edit built-in layouts and pages directly (with one-tap reset to defaults); the 123 numpad editor previews the full grid, side rails, and bottom row together. Define which letters share each key on 9-, 14-, and 18-key layouts directly in the editor.
- **Live keyboard height & one-handed width:** Adjust keyboard height continuously from **`50%–150%`** in **Input Options** or drag directly on the live keyboard via Quick Settings. Automatic bottom gap adapts to full-screen gesture navigation (or manually up to `96 dp`). In one-handed mode, drag the side handle to resize keyboard width live with proportional font scaling.
- **Large & foldable screens:** Splits into two halves past your width threshold with configurable per-row cut points, center gap, alignment, full-frame side margins, key spacing, and font scaling.

<p align="center">
  <img src=".github/screenshots/split-26.png" width="820" alt="Split 26-key layout on a large screen">
</p>

- **Appearances & fonts:** Material You wallpaper color extraction, built-in themes, JSON file import/export, and clipboard sharing (**Paste appearance JSON** / **Copy JSON**), shared with iOS. Import custom fonts separately for keys and the candidate bar.

<p align="center">
  <img src=".github/screenshots/appearances.png" width="820" alt="Songyan for Android appearances">
</p>

## Typing, Gestures & Extensions

- **Glide typing:** Optional swipe input for Songyan Pinyin across **26-, 18-, 14-key, and custom letter layouts** (including the 26-key English page of 9-key; Full Pinyin, Xiaohe / Ziranma / Microsoft Double Pinyin, and English), with live candidates while sliding, continuous composing, and stroke-by-stroke Backspace undo.
- **Typo repair & English memory:** 26-key neighboring-key touch-position correction works even with the language model off (including trailing `-ian`/`-ain` transpositions and Ziranma/Microsoft Double Pinyin), and English mode surfaces spelling suggestions for mistyped words. Completed English words are remembered locally (disabled in password and `IME_FLAG_NO_PERSONALIZED_LEARNING` fields).
- **Gestures & undo:** Spacebar cursor drag, progressive-speed **Swipe left on Delete to select**, optional **Swipe up on Delete to clear input**, and optional **Post-commit undo** to revert a committed Chinese phrase back to its spelling.
- **Clipboard, phrases & hardware keyboards:** Opt-in clipboard history (10–200 items, including quick-paste chips for images, GIFs, and videos), phrases, symbol library, emoji panel, and Bluetooth / hardware keyboard typing through the active RIME scheme (with candidate bar and F4 menu).
- **Offline dictation**. In **Voice input**, turn on **Offline recognition**, then download the model (about 694 MB) or import its ZIP file, and allow microphone access. Hold the toolbar microphone and speak. Slide down to cancel or up to lock recording. On release, the keyboard inserts the text or lets you review it first, depending on your settings.

<p align="center">
  <img src=".github/screenshots/voice-demo.webp" width="820" alt="Offline dictation — insert on release, or review and fix a word first">
</p>

- **Scripts and extensions** — Preview JavaScript results before replacing or inserting text. Install extensions built with [`:addon-api`](addon-api/README.md) (Apache-2.0) and enable text tools, voice input or custom panels under **Settings → Extensions**.

## Install

Requires **Android 11+**.

1. Download an APK from [GitHub Releases](https://github.com/Suzukaa-a/songyan-android/releases): `arm64-v8a` fits most modern devices; `universal` covers all supported ABIs.
2. Open Songyan and follow the setup guide to pick an input scheme and enable the keyboard in **Settings → System → Keyboard → On-screen keyboard** (path varies by OEM).

## Privacy

The RIME engine, `.sygr` / `.sylm` models, and learned dictionaries run locally on device. The keyboard service makes no network requests; network access only happens when you download or import schemes, dictionaries, or models in Settings, or when you run a JavaScript script you added (restricted to declared hosts or addresses you enter). Password fields and `IME_FLAG_NO_PERSONALIZED_LEARNING` fields disable learning, post-commit undo, and clipboard capture.

<details>
<summary>Full privacy policy</summary>

- **Local storage:** Learned words, phrases, clipboard history (off by default), settings, layouts, appearances, and RIME configs live in app-private storage and are removed on uninstall.
- **Network requests** — Downloads in Settings go directly to the file host, such as GitHub or Hugging Face. Scripts can send their input to declared hosts or addresses you configure. Plain `http` is restricted to localhost and LAN addresses.
- **Voice input** — With an offline model, recognition runs on the device and audio stays in memory. A selected voice script receives the recording. A selected extension handles its own recording and recognition.
- **Extensions:** Separate apps installed by you; Android manages their permissions.
- **Android backup:** When enabled on the device, system backup includes learned words, phrases, settings, layouts, appearances, and RIME configs, excluding clipboard history.
- **Permissions:** Internet / network state for user-initiated downloads and scripts; microphone for voice input; foreground service and notification while preparing a scheme; vibration for key haptics.

</details>

## Songyan Ecosystem

| Repository | Description |
| --- | --- |
| **songyan-android** (this repo) | Customizable RIME keyboard for Android |
| [songyan-ios](https://github.com/Suzukaa-a/songyan-ios) | Customizable RIME keyboard for iPhone and iPad |
| [songyan-pinyin](https://github.com/Suzukaa-a/songyan-pinyin) | Modern Simplified Chinese Pinyin & Double Pinyin RIME scheme, lexicon, Cantonese table & hotwords |
| [songyan-lm](https://github.com/Suzukaa-a/songyan-lm) | Typing, grammar and speech recognition models, on-device inference and the `librime` plugin |
| [songyan-asr](https://github.com/Suzukaa-a/songyan-asr) | On-device cleanup, punctuation and number formatting for Songyan dictation |

## Community

- [Telegram Group](https://t.me/+scK7ZgnDB7hjYTk1)
- [GitHub Issues](https://github.com/Suzukaa-a/songyan-android/issues)

## Build from Source

```bash
./gradlew assembleDebug                  # APK in app/build/outputs/apk/debug/
scripts/install-debug.sh --enable-ime    # install on a connected device and enable Songyan
```

- [CONTRIBUTING.md](CONTRIBUTING.md) — toolchain, checks, and rules
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module map and data flow
- [addon-api/README.md](addon-api/README.md) — external addon protocol (Apache-2.0)
- [SECURITY.md](SECURITY.md) — reporting security issues

## License & App Store Distribution

Copyright © 2026 Suzukaa-a. Licensed under [GPL-3.0-only](LICENSE) (`:addon-api` is Apache-2.0). Third-party licenses are listed under **Settings → About → Open Source Licenses**.

- **Exclusive official store distribution & trademarks (all versions from initial commit onward):** Official app store distribution of Songyan (松烟) — including Google Play, the Apple App Store, and other app stores or marketplaces — is reserved exclusively for the copyright holder (**Suzukaa-a**), unless prior written authorization or a license exception has been granted. Under GPLv3 §7(e), GPL-3.0 grants no trademark, trade name, or brand rights: without prior written permission from Suzukaa-a, no third party may publish or distribute any build from any commit (from the initial commit onward) on any app store using the name **Songyan / 松烟**, its logo or app icons, or official application identifiers (`app.songyan.ime`).
- **Authorization & exceptions:** If you would like written authorization for app store distribution or a separate commercial license exception, please contact Suzukaa-a.
