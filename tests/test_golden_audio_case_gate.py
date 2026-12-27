"""CI rejects each of the four audio language goldens when omitted, skipped or unpaired (FIX-21).

Each case is damaged on its own, fed to the checkers Android smoke calls, and then to the
smoke workflow's own shell script with `adb`, `gradlew` and `git` replaced by stubs.
"""

import contextlib
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from scripts import assert_android_smoke_execution
from scripts.verify_android_golden_exports import NAMES, PNG_SIGNATURE, verify

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import run_instrumentation_class as runner  # noqa: E402

WORKFLOW = ROOT / ".github" / "workflows" / "android-smoke.yml"
SOURCE = ROOT / "app/src/androidTest/java/com/ekkus/offlineytplayer/ui/ProductionComposeGoldenTest.kt"
GOLDEN_CLASS = "com.ekkus.offlineytplayer.ui.ProductionComposeGoldenTest"
AUDIO_CASES = {
    "add_audio_summary": "golden_add_audio_summary",
    "add_audio_languages_short": "golden_add_audio_languages_short",
    "add_audio_languages_long": "golden_add_audio_languages_long",
    "player_audio_languages": "golden_player_audio_languages",
}
IGNORED, ASSUMPTION_FAILURE = -3, -4


def required_methods():
    return re.findall(rf"--required-test {re.escape(GOLDEN_CLASS)}#(\w+)", WORKFLOW.read_text())


def instrumentation_output(statuses):
    """`am instrument -r` output for these methods and their final status codes."""
    lines = []
    for method, code in statuses.items():
        for status in (1, code):
            lines += [
                f"INSTRUMENTATION_STATUS: class={GOLDEN_CLASS}",
                f"INSTRUMENTATION_STATUS: test={method}",
                f"INSTRUMENTATION_STATUS_CODE: {status}",
            ]
    return "\n".join(lines + ["INSTRUMENTATION_CODE: -1"]) + "\n"


def passing_run():
    return {method: 0 for method in required_methods()}


def damaged_runs(method):
    """The same run with one method omitted, ignored or assumption-failed."""
    complete = passing_run()
    return {
        "omitted": {name: code for name, code in complete.items() if name != method},
        "ignored": {**complete, method: IGNORED},
        "assumption failed": {**complete, method: ASSUMPTION_FAILURE},
    }


def write_results(statuses, directory):
    run = runner.parse_instrumentation(instrumentation_output(statuses))
    runner.write_junit_xml(run, directory / "TEST-device.xml", "device")


def write_exports(directory, suffix=".sha256"):
    directory.mkdir(parents=True, exist_ok=True)
    for index, name in enumerate(NAMES):
        (directory / f"{name}.png").write_bytes(PNG_SIGNATURE + b"sample-image")
        (directory / f"{name}{suffix}").write_text(f"{name}={index:064x}\n")


class CheckerTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.tmp = Path(temp.name)

    def guard(self, statuses):
        write_results(statuses, self.tmp)
        argv = ["guard", "--results-dir", str(self.tmp), "--required-class", GOLDEN_CLASS]
        for method in required_methods():
            argv += ["--required-test", f"{GOLDEN_CLASS}#{method}"]
        output = io.StringIO()
        with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(output):
            return assert_android_smoke_execution.main(), output.getvalue()

    def verifier(self, directory):
        output = io.StringIO()
        with contextlib.redirect_stderr(output), contextlib.redirect_stdout(io.StringIO()):
            return verify(directory), output.getvalue()

    def test_all_24_cases_present_and_paired_pass(self):
        self.assertEqual(24, len(passing_run()))
        code, output = self.guard(passing_run())
        self.assertEqual(0, code, output)
        self.assertIn("ANDROID_SMOKE_REQUIRED_TESTS_OK count=24", output)
        for suffix in (".sha256", ".sha256.txt"):
            with self.subTest(suffix):
                write_exports(self.tmp / suffix, suffix)
                self.assertEqual((0, ""), self.verifier(self.tmp / suffix))

    def test_each_case_omitted_or_skipped_is_rejected_by_name(self):
        for method in AUDIO_CASES.values():
            for state, statuses in damaged_runs(method).items():
                with self.subTest(method=method, state=state):
                    code, output = self.guard(statuses)
                    self.assertEqual(1, code, output)
                    missing = [line for line in output.splitlines() if "MISSING_REQUIRED" in line]
                    self.assertEqual([f"ANDROID_SMOKE_MISSING_REQUIRED_TEST {GOLDEN_CLASS}#{method}"], missing)

    def test_each_case_without_its_png_or_hash_is_rejected_by_name(self):
        for name in AUDIO_CASES:
            for suffix in (".sha256", ".sha256.txt"):
                for gone, message in (
                    (".png", "missing or invalid PNG"),
                    (suffix, "missing raster SHA-256 sidecar"),
                ):
                    with self.subTest(name=name, gone=gone, spelling=suffix):
                        directory = self.tmp / f"{name}-{gone}-{suffix}"
                        write_exports(directory, suffix)
                        (directory / f"{name}{gone}").unlink()
                        code, output = self.verifier(directory)
                        self.assertEqual(1, code)
                        self.assertEqual([f"ANDROID_GOLDEN_EVIDENCE_MISSING: {name}: {message}"], output.splitlines())
                        self.assertFalse((directory / "golden-raster-sha256.txt").exists())


class SourceAndPinnedListTest(unittest.TestCase):
    def test_each_case_has_its_method_export_name_pin_and_requirement(self):
        source = SOURCE.read_text()
        pinned = re.findall(r'"(\w+)" to setOf\(', source)
        self.assertEqual(sorted(NAMES), sorted(pinned))
        for name, method in AUDIO_CASES.items():
            with self.subTest(name):
                body = source.split(f"fun {method}()", 1)[1].split("@Test", 1)[0]
                self.assertIn(f'assertGolden("{name}")', body)
                self.assertIn(method, required_methods())


class SmokeWorkflowTest(unittest.TestCase):
    """Runs the workflow's script, so a checker whose failure the script drops is caught."""

    def script(self):
        block = WORKFLOW.read_text().split("          script: >-\n", 1)[1].split("\n      - name:", 1)[0]
        lines = block.splitlines()
        self.assertTrue(all(re.match(r" {12}\S", line) for line in lines), "script is no longer one folded line")
        return " ".join(line.strip() for line in lines)

    def run_job(self, statuses, remove=None):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            (work / "scripts").mkdir()
            (work / "bin").mkdir()
            for name in ("assert_android_smoke_execution.py", "verify_android_golden_exports.py"):
                shutil.copy(ROOT / "scripts" / name, work / "scripts" / name)
            for name in (
                "run_base_android_smoke.sh",
                "run_required_android_smoke.sh",
                "register_download_setup_golden_variant.py",
                "summarize_android_test_failures.py",
                "print_changed_golden_pngs.py",
            ):
                (work / "scripts" / name).write_text("")
            write_results(statuses, work / "results")
            write_exports(work / "exports", ".sha256.txt")
            if remove:
                (work / "exports" / remove).unlink()
            stubs = {
                "gradlew": 'case "$*" in *ProductionComposeGoldenTest*)\n'
                "  mkdir -p app/build/outputs/androidTest-results/connected\n"
                "  cp results/* app/build/outputs/androidTest-results/connected/ ;;\nesac\n",
                "bin/adb": 'case "$1 $2" in "pull /sdcard/Download/"*) cp exports/* "$3" ;; "pull "*) exit 1 ;; esac\n',
                "bin/git": "",
            }
            for name, body in stubs.items():
                (work / name).write_text(f"#!/bin/sh\n{body}")
                (work / name).chmod(0o755)
            return subprocess.run(
                ["sh", "-c", self.script()],
                cwd=work,
                capture_output=True,
                text=True,
                timeout=120,
                env={"PATH": f"{work / 'bin'}{os.pathsep}{os.environ['PATH']}"},
            )

    def test_the_job_passes_with_all_24_cases(self):
        result = self.run_job(passing_run())
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("ANDROID_GOLDEN_EVIDENCE_OK: 24 ", result.stdout)
        self.assertIn("ANDROID_SMOKE_REQUIRED_TESTS_OK count=24", result.stdout)

    def test_the_job_fails_for_each_case_omitted_or_skipped(self):
        for method in AUDIO_CASES.values():
            for state, statuses in damaged_runs(method).items():
                with self.subTest(method=method, state=state):
                    result = self.run_job(statuses)
                    self.assertNotEqual(0, result.returncode, result.stdout)
                    self.assertIn(f"ANDROID_SMOKE_MISSING_REQUIRED_TEST {GOLDEN_CLASS}#{method}\n", result.stdout)

    def test_the_job_fails_for_each_case_without_its_png_or_hash(self):
        for name in AUDIO_CASES:
            for suffix in (".png", ".sha256.txt"):
                with self.subTest(name=name, gone=suffix):
                    result = self.run_job(passing_run(), remove=f"{name}{suffix}")
                    self.assertNotEqual(0, result.returncode, result.stdout)
                    self.assertIn(f"ANDROID_GOLDEN_EVIDENCE_MISSING: {name}: ", result.stderr)


if __name__ == "__main__":
    unittest.main()
