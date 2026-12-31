"""Verify GitHub Actions workflows pin remote actions and disable checkout credential persistence.

Checks every .github/workflows/*.yml (and *.yaml) file for two supply-chain rules:
1. Every remote `uses:` reference must pin to a full 40-character hexadecimal commit SHA.
2. Every `actions/checkout` step must set `persist-credentials: false`.

Uses only the Python standard library so it can run directly in CI without extra dependencies.
"""

from __future__ import annotations

import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

SHA_RE = re.compile(r"^[0-9a-f]{40}$")
BLOCK_SCALAR_RE = re.compile(r"^[|>](?:[+-]\d*|\d+[+-]?)?$")
KEY_VALUE_RE = re.compile(r"^([A-Za-z0-9_.-]+)\s*:(?:\s+(.*)|\s*)$")
FLOW_PAIR_RE = re.compile(
    r"""(['"]?)([A-Za-z0-9_.-]+)\1\s*:\s*('[^']*'|"[^"]*"|[^,}\s]+)"""
)


@dataclass
class Step:
    indent: int
    line: int
    uses: str | None = None
    uses_line: int | None = None
    with_indent: int | None = None
    with_values: dict[str, str] = field(default_factory=dict)


def _strip_comment(raw: str) -> str:
    """Strip an unquoted trailing YAML comment (preceded by whitespace or at start)."""
    in_single = False
    in_double = False
    escaped = False
    for index, char in enumerate(raw):
        if escaped:
            escaped = False
            continue
        if in_double and char == "\\":
            escaped = True
            continue
        if char == "'" and not in_double:
            in_single = not in_single
        elif char == '"' and not in_single:
            in_double = not in_double
        elif char == "#" and not in_single and not in_double:
            if index == 0 or raw[index - 1].isspace():
                return raw[:index].rstrip()
    return raw.rstrip()


def _parse_scalar(raw: str) -> str:
    value = _strip_comment(raw).strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
        return value[1:-1]
    return value


def _parse_flow_mapping(raw: str) -> dict[str, str]:
    inner = _strip_comment(raw).strip()
    if not (inner.startswith("{") and inner.endswith("}")):
        return {}
    result: dict[str, str] = {}
    for match in FLOW_PAIR_RE.finditer(inner[1:-1]):
        key = match.group(2)
        val = _parse_scalar(match.group(3))
        result[key] = val
    return result


def _is_block_scalar(raw: str) -> bool:
    return bool(BLOCK_SCALAR_RE.match(_strip_comment(raw).strip()))


def _check_uses(path: Path, line: int, uses: str, violations: list[str]) -> bool:
    """Validate a single `uses:` value. Returns True if it references actions/checkout."""
    if uses.startswith("./") or uses.startswith("../"):
        return False
    if "@" not in uses:
        violations.append(f"{path}:{line}: unpinned action reference '{uses}' (missing @<40-char-sha>)")
        return uses.lower() == "actions/checkout"
    action, ref = uses.rsplit("@", 1)
    if not SHA_RE.match(ref):
        violations.append(
            f"{path}:{line}: action '{action}' must be pinned to a 40-character commit SHA, found '@{ref}'"
        )
    return action.lower() == "actions/checkout"


def _finalize_step(
    path: Path,
    step: Step,
    violations: list[str],
) -> tuple[int, int]:
    """Validate a completed step. Returns (actions_checked, checkouts_checked)."""
    if step.uses is None or step.uses_line is None:
        return 0, 0
    is_checkout = _check_uses(path, step.uses_line, step.uses, violations)
    if is_checkout:
        persist = step.with_values.get("persist-credentials")
        if persist is None or persist.lower() != "false":
            violations.append(
                f"{path}:{step.uses_line}: actions/checkout must set 'persist-credentials: false'"
            )
        return 1, 1
    return 1, 0


def check_workflow_file(path: Path) -> tuple[list[str], int, int]:
    """Check one workflow file. Returns (violations, actions_count, checkouts_count)."""
    violations: list[str] = []
    actions = 0
    checkouts = 0
    step: Step | None = None
    block_indent: int | None = None

    lines = path.read_text(encoding="utf-8").splitlines()
    for lineno, raw_line in enumerate(lines, start=1):
        stripped = raw_line.strip()
        if not stripped:
            continue

        indent = len(raw_line) - len(raw_line.lstrip(" "))

        if block_indent is not None:
            if indent > block_indent:
                continue
            block_indent = None

        if stripped.startswith("#"):
            continue

        if step is not None and indent <= step.indent:
            a, c = _finalize_step(path, step, violations)
            actions += a
            checkouts += c
            step = None

        if stripped == "-" or stripped.startswith("- "):
            step = Step(indent=indent, line=lineno)
            rest = stripped[1:].lstrip(" ")
            if not rest or rest.startswith("#"):
                continue
            key_indent = len(raw_line) - len(rest)
            match = KEY_VALUE_RE.match(rest)
            if not match:
                continue
            key, raw_val = match.group(1), match.group(2) or ""
            if _is_block_scalar(raw_val):
                block_indent = key_indent
                continue
            if key == "uses":
                step.uses = _parse_scalar(raw_val)
                step.uses_line = lineno
            elif key == "with":
                if _strip_comment(raw_val).strip().startswith("{"):
                    step.with_values.update(_parse_flow_mapping(raw_val))
                else:
                    step.with_indent = key_indent
            continue

        match = KEY_VALUE_RE.match(stripped)
        if not match:
            continue
        key, raw_val = match.group(1), match.group(2) or ""

        if _is_block_scalar(raw_val):
            block_indent = indent
            continue

        if step is not None:
            if step.with_indent is not None:
                if indent > step.with_indent:
                    step.with_values[key] = _parse_scalar(raw_val)
                    continue
                step.with_indent = None
            if key == "uses":
                step.uses = _parse_scalar(raw_val)
                step.uses_line = lineno
            elif key == "with":
                if _strip_comment(raw_val).strip().startswith("{"):
                    step.with_values.update(_parse_flow_mapping(raw_val))
                else:
                    step.with_indent = indent
        elif key == "uses":
            _check_uses(path, lineno, _parse_scalar(raw_val), violations)
            actions += 1

    if step is not None:
        a, c = _finalize_step(path, step, violations)
        actions += a
        checkouts += c

    return violations, actions, checkouts


def collect_workflow_files(paths: list[Path]) -> list[Path]:
    files: list[Path] = []
    for target in paths:
        if target.is_dir():
            matched = sorted(
                p for p in target.iterdir()
                if p.is_file() and p.suffix in (".yml", ".yaml")
            )
            files.extend(matched)
        elif target.is_file():
            files.append(target)
        else:
            raise FileNotFoundError(str(target))
    return files


def main(argv: list[str] | None = None) -> int:
    arguments = sys.argv[1:] if argv is None else argv
    if arguments:
        targets = [Path(arg) for arg in arguments]
    else:
        repo_root = Path(__file__).resolve().parents[1]
        targets = [repo_root / ".github" / "workflows"]

    try:
        files = collect_workflow_files(targets)
    except FileNotFoundError as exc:
        print(f"workflow path not found: {exc}", file=sys.stderr)
        return 64

    if not files:
        print(f"no workflow files found under: {', '.join(str(t) for t in targets)}", file=sys.stderr)
        return 1

    all_violations: list[str] = []
    total_actions = 0
    total_checkouts = 0
    for workflow in files:
        violations, actions, checkouts = check_workflow_file(workflow)
        all_violations.extend(violations)
        total_actions += actions
        total_checkouts += checkouts

    if all_violations:
        for violation in all_violations:
            print(violation, file=sys.stderr)
        return 1

    print(
        f"workflow security check passed: {len(files)} file(s), "
        f"{total_actions} action(s), {total_checkouts} checkout(s)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
