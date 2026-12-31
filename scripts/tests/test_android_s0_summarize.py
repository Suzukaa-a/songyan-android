"""Tests for scripts/probes/android-s0/summarize.py.

Run with: PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/tests -v

Covers partial report handling in main(): loading JSON before reading recording.perSecond so a
first partial report does not hit NameError, a partial report after a complete report does not
reuse the previous file's data, and an unreadable partial JSON file records both invalid and
partial summary entries.
"""

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
SUMMARIZE = SCRIPTS / "probes" / "android-s0" / "summarize.py"


def make_record_report(seconds, complete=True):
    recording = {
        "permission": "granted",
        "readErrors": 0,
        "totalFrames": max(1, len(seconds)) * 8000,
        "deviceSecure": False,
        "screenInteractiveAtStart": True,
        "keyguardLockedAtStart": False,
        "perSecond": [
            {
                "second": sec,
                "frames": 8000,
                "peak": 100,
                "recordingState": 3,
                "atMs": (sec + 1) * 1000,
                "screenInteractive": True,
                "keyguardLocked": False,
                "silenced": False,
            }
            for sec in seconds
        ],
    }
    if complete is not None:
        recording["complete"] = complete
    return {
        "scenario": "record",
        "where": "ime",
        "foreground": True,
        "device": {"sdk": 36},
        "recording": recording,
    }


def run_cli(*args):
    return subprocess.run(
        [sys.executable, str(SUMMARIZE), *map(str, args)],
        capture_output=True,
        text=True,
        check=False,
    )


class AndroidS0SummarizeTest(unittest.TestCase):
    def test_first_partial_report_extracts_last_second(self):
        with tempfile.TemporaryDirectory() as directory:
            partial_path = Path(directory, "record-ime-run1.partial.json")
            partial_path.write_text(
                json.dumps(make_record_report([0, 1, 4], complete=None)),
                encoding="utf-8",
            )
            result = run_cli(directory)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("PARTIAL ", result.stdout)
        self.assertIn(
            "partial only: record-ime-run1 (incomplete report; the last sample is second 4)",
            result.stdout,
        )

    def test_complete_report_before_partial_report_uses_partial_data(self):
        with tempfile.TemporaryDirectory() as directory:
            complete_path = Path(directory, "a-complete.json")
            complete_path.write_text(
                json.dumps(make_record_report([0, 5, 9], complete=True)),
                encoding="utf-8",
            )
            partial_path = Path(directory, "b-partial.partial.json")
            partial_path.write_text(
                json.dumps(make_record_report([0, 2], complete=None)),
                encoding="utf-8",
            )
            result = run_cli(directory)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(
            "partial only: b-partial (incomplete report; the last sample is second 2)",
            result.stdout,
        )
        self.assertNotIn("the last sample is second 9", result.stdout)

    def test_complete_report_before_empty_partial_does_not_reuse_previous_data(self):
        with tempfile.TemporaryDirectory() as directory:
            complete_path = Path(directory, "a-complete.json")
            complete_path.write_text(
                json.dumps(make_record_report([0, 9], complete=True)),
                encoding="utf-8",
            )
            partial_path = Path(directory, "b-empty.partial.json")
            partial_path.write_text(
                json.dumps(make_record_report([], complete=None)),
                encoding="utf-8",
            )
            result = run_cli(directory)
        self.assertEqual(1, result.returncode)
        self.assertIn(
            "partial only: b-empty (incomplete report; the last sample is second ?)",
            result.stdout,
        )
        self.assertNotIn("the last sample is second 9", result.stdout)

    def test_unreadable_partial_json_records_invalid_and_partial_entry(self):
        with tempfile.TemporaryDirectory() as directory:
            complete_path = Path(directory, "a-complete.json")
            complete_path.write_text(
                json.dumps(make_record_report([0, 7], complete=True)),
                encoding="utf-8",
            )
            broken_path = Path(directory, "b-broken.partial.json")
            broken_path.write_text('{"scenario": "record", "recording": ', encoding="utf-8")
            result = run_cli(directory)
        self.assertEqual(1, result.returncode)
        self.assertIn(
            "partial only: b-broken (incomplete report; the last sample is second ?)",
            result.stdout,
        )
        self.assertIn("INVALID reports: 1", result.stdout)
        self.assertIn("b-broken.partial: unreadable:", result.stdout)


if __name__ == "__main__":
    unittest.main()
