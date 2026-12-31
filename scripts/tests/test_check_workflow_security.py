"""Behaviour tests for scripts/check-workflow-security.py.

Run with: PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests
"""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
CHECK = REPO / "scripts" / "check-workflow-security.py"
SHA_A = "fbc6f3992d24b796d5a048ff273f7fcc4a7b6c09"
SHA_B = "b6effb05e454b25005698d916606bdc6ffcbf961"


class WorkflowSecurityCheckTest(unittest.TestCase):
    def run_check(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, str(CHECK), *args],
            capture_output=True,
            text=True,
        )

    def run_on_workflow(self, content: str, filename: str = "test.yml") -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as directory:
            workflow = Path(directory) / filename
            workflow.write_text(content, encoding="utf-8")
            return self.run_check(directory)

    def test_repository_workflows_pass(self):
        result = self.run_check()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("workflow security check passed", result.stdout)

    def test_pinned_actions_and_disabled_credentials_pass(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{SHA_A} # v5.1.0
        with:
          persist-credentials: false
          fetch-depth: 0
      - name: Setup Java
        uses: actions/setup-java@{SHA_B} # v5.7.0
        with:
          distribution: temurin
"""
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("2 action(s), 1 checkout(s)", result.stdout)

    def test_mutable_tag_fails(self):
        result = self.run_on_workflow(
            """
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/setup-java@v5
"""
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("40-character commit SHA", result.stderr)
        self.assertIn("@v5", result.stderr)

    def test_short_sha_fails(self):
        result = self.run_on_workflow(
            """
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/setup-java@b6effb05e454
"""
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("40-character commit SHA", result.stderr)

    def test_checkout_without_with_fails(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{SHA_A} # v5.1.0
"""
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("persist-credentials: false", result.stderr)

    def test_checkout_without_persist_credentials_fails(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{SHA_A} # v5.1.0
        with:
          fetch-depth: 0
"""
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("persist-credentials: false", result.stderr)

    def test_checkout_with_persist_credentials_true_fails(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{SHA_A} # v5.1.0
        with:
          persist-credentials: true
"""
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("persist-credentials: false", result.stderr)

    def test_checkout_with_before_uses_passes(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - name: Checkout repo
        with:
          persist-credentials: "false" # inline comment
        uses: "actions/checkout@{SHA_A}"
"""
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_local_action_is_allowed(self):
        result = self.run_on_workflow(
            """
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: ./.github/actions/local-helper
"""
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_uses_inside_block_scalar_is_ignored(self):
        result = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@{SHA_A} # v5.1.0
        with:
          persist-credentials: false
      - name: Print example
        run: |
          - uses: actions/checkout@v5
          uses: some/action@main
"""
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("1 action(s), 1 checkout(s)", result.stdout)

    def test_reusable_workflow_uses_is_checked(self):
        bad = self.run_on_workflow(
            """
name: Test
on: push
jobs:
  call:
    uses: org/repo/.github/workflows/reusable.yml@main
"""
        )
        self.assertEqual(bad.returncode, 1)
        self.assertIn("40-character commit SHA", bad.stderr)

        good = self.run_on_workflow(
            f"""
name: Test
on: push
jobs:
  call:
    uses: org/repo/.github/workflows/reusable.yml@{SHA_A}
"""
        )
        self.assertEqual(good.returncode, 0, good.stderr)

    def test_empty_directory_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            result = self.run_check(directory)
        self.assertEqual(result.returncode, 1)
        self.assertIn("no workflow files found", result.stderr)


if __name__ == "__main__":
    unittest.main()
