# AGENTS.md

Repository instructions for coding agents working in `songyan-android`. Read [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for project rules and module boundaries.

## Local checks

Run the checks that match your change before committing. CI runs all of these in the `check (lint-test)` job:

```bash
# Shell script syntax and static analysis
for script in scripts/*.sh native/scripts/*.sh; do bash -n "$script"; done
shellcheck -S warning scripts/*.sh native/scripts/*.sh

# Kotlin formatting (build-logic composite build and root project)
./gradlew -p build-logic ktlintCheck
./gradlew ktlintCheck

# Module dependency boundaries
./gradlew checkDependencyBoundaries --no-configuration-cache

# Python script helper tests
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v

# Android Lint and JVM unit tests
./gradlew lint test
```

To auto-format Kotlin files:

```bash
./gradlew -p build-logic ktlintFormat
./gradlew ktlintFormat
```

## Synced files

Do not edit files listed in `scripts/ios-sync-manifest` directly in this repository (including `native/scripts/gen-builtin-companions.sh`). Make changes in `songyan-ios` and sync them with `scripts/sync-from-ios.sh /path/to/songyan-ios`.
