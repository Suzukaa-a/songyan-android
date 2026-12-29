# AGENTS.md

Guidance for contributors and coding agents working in `songyan-android`. See [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for project rules and module boundaries.

## Pre-commit setup

Install [`pre-commit`](https://pre-commit.com/) and register the repository hooks once after cloning:

```bash
pre-commit install
```

Run all configured hooks across the entire repository:

```bash
pre-commit run --all-files
```

The default `pre-commit` stage runs fast checks on staged files:
- Trailing whitespace, end-of-file newline, merge-conflict markers, YAML (excluding Rime `.dict.yaml`), and JSON syntax checks.
- `./gradlew --console=plain ktlintCheck` when Kotlin or Gradle files change.
- `./gradlew --console=plain checkDependencyBoundaries --no-configuration-cache` when Kotlin, Gradle, or `gradle/libs.versions.toml` files change.
- `python3 -m py_compile` on staged Python files, `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v` when `scripts/` files change, and `bash -n` on staged `.sh` scripts.

Heavy Android lint, full unit/instrumented test suites, and native APK assembly are excluded from `pre-commit` to keep commits fast and must be run before pushing or opening a pull request.

## Local lint and test commands

| Command | Purpose | Notes |
| --- | --- | --- |
| `./gradlew --console=plain checkDependencyBoundaries --no-configuration-cache` | Verifies module dependency boundaries | Fast; runs in CI `check (lint-test)`. |
| `./gradlew --console=plain ktlintCheck` | Checks Kotlin and Gradle formatting | Use `./gradlew ktlintFormat` to auto-format. |
| `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v` | Runs Python helper script tests | Fast; runs in CI `check (lint-test)`. |
| `scripts/gen-zh-hant-strings.sh --check` | Verifies generated Traditional Chinese `strings.xml` resources | Requires pinned OpenCC 1.1.9 on `PATH`. |
| `./gradlew --console=plain ktlintCheck lint test` | Runs ktlint, Android Lint, and JVM unit tests | Matches CI `check (lint-test)`. |
| `./gradlew --console=plain assembleDebug assembleRelease :benchmark:assemble :script:assembleDebug` | Builds Debug/Release APKs, benchmark module, and script native library | Matches CI `check (assemble)`. Use `-Psongyan.abis=arm64-v8a` for faster local debug iterations only. |
| `scripts/check-native-engine.sh <apk>` | Checks 16 KB alignment, required symbols, and librime version in built APKs | Runs in CI `check (assemble)`. |
| `scripts/check-release-mapping.sh app/build/outputs/mapping/release/mapping.txt` | Verifies shrunk release keeps script JNI entry points | Runs in CI `check (assemble)`. |
| `scripts/check-apk-script-library.sh <apk>` | Verifies `libsongyan-script.so` is packaged for every ABI | Runs in CI `check (assemble)`. |
| `./gradlew --console=plain :core:rime:connectedDebugAndroidTest` | Runs `:core:rime` instrumented tests on a device or emulator | Run one module per Gradle invocation. |
| `./gradlew --console=plain :ime:connectedDebugAndroidTest` | Runs `:ime` instrumented tests on a device or emulator | Run one module per Gradle invocation. |
| `./gradlew --console=plain :script:connectedDebugAndroidTest` | Runs `:script` instrumented tests on a device or emulator | Run one module per Gradle invocation. |

## CI parity (`.github/workflows/ci.yml`)

Every pull request and push to `main` runs these GitHub Actions jobs on `ubuntu-latest` (JDK 21, Android SDK 37, NDK 30.0.16248370, CMake 3.31.6):

1. **`check (lint-test)`**:
   - `./gradlew --console=plain checkDependencyBoundaries --no-configuration-cache`
   - `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v`
   - `scripts/gen-zh-hant-strings.sh --check` (with pinned OpenCC 1.1.9)
   - `./gradlew --console=plain ktlintCheck lint test`
2. **`check (assemble)`**:
   - `./gradlew --console=plain assembleDebug assembleRelease :benchmark:assemble :script:assembleDebug`
   - Verifies `libsongyan-script.so` for `arm64-v8a`, `x86_64`, `armeabi-v7a`, plus `scripts/check-native-engine.sh`, `scripts/check-release-mapping.sh`, and `scripts/check-apk-script-library.sh`.
3. **`emulator`** (API 30 & API 34, 4 shards): Runs `:core:rime:connectedDebugAndroidTest`, `:ime:connectedDebugAndroidTest`, and `:script:connectedDebugAndroidTest` with `scripts/check-instrumented-results.py`.
4. **`addon-host`** (API 34): Builds and installs `:addon-sample` and runs `:addon-sample:connectedDebugAndroidTest` and `:app:connectedDebugAndroidTest` (`app.songyan.ime.addons`).
5. **`ios-sync`** (when `vars.IOS_REPOSITORY` is set): Runs `scripts/check-ios-sync.sh`.

## Guardrails

- Never edit files listed in [scripts/ios-sync-manifest](scripts/ios-sync-manifest) by hand; change them in `songyan-ios` and sync with `scripts/sync-from-ios.sh`.
- Never edit Traditional Chinese (`values-b+zh+Hant/`) strings by hand; regenerate them with `scripts/gen-zh-hant-strings.sh`.
- Do not bypass hooks (`--no-verify`) or disable lint rules to make checks pass.
