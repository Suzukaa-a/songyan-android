# Repository Agent Instructions

Follow [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for architecture boundaries, code style, and project rules.

## Local Verification Commands

Run the checks matching your changes before finishing. These mirror `.github/workflows/ci.yml`:

### Shell and Python scripts

```bash
find scripts native/scripts -name '*.sh' | sort | while IFS= read -r script; do bash -n "$script"; done
find scripts native/scripts -name '*.sh' | sort | xargs shellcheck -S warning
find . -path './.git' -prune -o -path './.local' -prune -o -name '*.py' -print | sort | xargs env PYTHONPYCACHEPREFIX="${TMPDIR:-/tmp}/songyan-pycache" PYTHONDONTWRITEBYTECODE=1 python3 -m py_compile
ruff check --select F,E9 scripts native/scripts core/rime/src/androidTest/assets/engine-fixtures/builtin
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v
```

CI pins `ruff==0.17.6` and scopes checks to `--select F,E9`.

### Gradle lint, unit tests, and builds

```bash
./gradlew --console=plain checkDependencyBoundaries --no-configuration-cache
./gradlew --console=plain -p build-logic ktlintCheck
./gradlew --console=plain ktlintCheck lint test
./gradlew --console=plain assembleDebug assembleRelease :benchmark:assemble :script:assembleDebug
```

### Traditional Chinese string resources

When editing `values-zh/` strings, regenerate `values-b+zh+Hant/` with pinned OpenCC 1.1.9 rather than editing Traditional Chinese files by hand:

```bash
scripts/gen-zh-hant-strings.sh --check
```

## Guardrails

- Do not hand-edit files synced from the iOS repository listed in `scripts/ios-sync-manifest` (including `native/scripts/instrument-grammar.py`, `native/scripts/gen-builtin-companions.sh`, and `core/rime/src/androidTest/assets/engine-fixtures/builtin/`).
- Run instrumented tests one Gradle module invocation at a time when a device or emulator is attached.
- Do not commit build output, logs, `.pyc` files, or files under `.local/` or `.scratch/`.
