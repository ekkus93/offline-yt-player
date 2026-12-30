"""Exercise the base Android smoke driver without an emulator or Gradle download."""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
DRIVER = REPO / "scripts/run_base_android_smoke.sh"
CHECKER = REPO / "scripts/assert_android_smoke_execution.py"
WORKFLOW = REPO / ".github/workflows/android-smoke.yml"

# The fake gradlew only records the one up-front APK build.
FAKE_GRADLEW = """#!/usr/bin/env python3
import pathlib
import sys
assert sys.argv[1:] == ['--no-daemon', 'assembleDebug', 'assembleDebugAndroidTest'], sys.argv
with pathlib.Path('build-calls.log').open('a') as out:
    out.write('build\\n')
"""

# The fake runner writes one executed test for the requested class unless that
# class is listed as failing (non-zero exit) or as producing no XML (skipped).
FAKE_RUNNER = """#!/usr/bin/env python3
import pathlib
import sys
import xml.etree.ElementTree as ET
assert pathlib.Path('build-calls.log').exists(), 'APKs must be built before any class runs'
assert len(sys.argv) == 3 and sys.argv[1] == '--class', sys.argv
name = sys.argv[2]
# AGP runs only the first class of a comma-delimited list; the driver must never use one.
assert ',' not in name and '#' not in name, name
with pathlib.Path('gradle-calls.log').open('a') as out:
    out.write(name + '\\n')
root = pathlib.Path('app/build/outputs/androidTest-results/connected')
root.mkdir(parents=True, exist_ok=True)
if name.endswith('.__FAILING__'):
    sys.exit(1)
if name.endswith('.__NO_XML__'):
    sys.exit(0)
suite = ET.Element('testsuite')
if name.endswith('.Rmd1502SplitAvOfflineInstrumentedTest'):
    outcomes = __SPLIT_OUTCOMES__
else:
    outcomes = {'runs': 'passed'}
for method, outcome in outcomes.items():
    case = ET.SubElement(suite, 'testcase', classname=name, name=method)
    if outcome == 'skipped':
        ET.SubElement(case, 'skipped')
    elif outcome == 'failed':
        ET.SubElement(case, 'failure')
target = root / 'TEST-mock.xml'
ET.ElementTree(suite).write(target, encoding='unicode')
if name.endswith('.Rmd1502SplitAvOfflineInstrumentedTest'):
    if __MALFORMED__:
        target.write_text('<testsuite><testcase')
    # The real runner exits non-zero when a test failed.
    if 'failed' in outcomes.values():
        sys.exit(1)
"""

SPLIT = "com.ekkus.offlineytplayer.downloads.Rmd1502SplitAvOfflineInstrumentedTest"
PLAYBACK = "scheduledSeparateVideoAndAudioPlayOfflineThroughCanonicalSession"
IDENTITY = "fileIdentityRejectsDeviceProtectedLookalike"
SEED = "coldStartSeedPersistsSeparateVideoAndAudio"
VERIFY = "coldStartVerificationReopensPersistedSplitAvOffline"
# What an ordinary API 29 smoke run reports.
SPLIT_OUTCOMES = {PLAYBACK: "passed", IDENTITY: "passed", SEED: "skipped", VERIFY: "skipped"}


def driver_classes() -> list[str]:
    return re.findall(r"^\s+(com\.ekkus\.offlineytplayer\.[\w.]+)(?: \\)?$", DRIVER.read_text(), re.M)


class BaseSmokeDriverTests(unittest.TestCase):
    def run_driver(
        self,
        failing: str = "NONE",
        no_xml: str = "NONE",
        split_outcomes: dict[str, str] | None = None,
        malformed: bool = False,
        stale: bool = False,
    ):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / "scripts"
            scripts.mkdir()
            shutil.copy2(DRIVER, scripts / DRIVER.name)
            shutil.copy2(CHECKER, scripts / CHECKER.name)
            (scripts / "summarize_android_test_failures.py").write_text("print('summary')\n")
            (root / "gradlew").write_text(FAKE_GRADLEW, encoding="utf-8")
            (root / "gradlew").chmod(0o755)
            if stale:
                # Passing reports left over from an earlier run, in both places.
                xml = "".join(
                    f'<testcase classname="{SPLIT}" name="{method}"/>' for method in (PLAYBACK, IDENTITY)
                )
                for folder in (
                    "app/build/outputs/androidTest-results/connected",
                    "app/build/reports/androidSmokeLogs/base-Rmd1502SplitAvOfflineInstrumentedTest-results",
                ):
                    (root / folder).mkdir(parents=True)
                    (root / folder / "TEST-stale.xml").write_text(f"<testsuite>{xml}</testsuite>")
            (scripts / "run_instrumentation_class.py").write_text(
                FAKE_RUNNER.replace("__FAILING__", failing)
                .replace("__NO_XML__", no_xml)
                .replace("__SPLIT_OUTCOMES__", repr(SPLIT_OUTCOMES if split_outcomes is None else split_outcomes))
                .replace("__MALFORMED__", str(malformed)),
                encoding="utf-8",
            )
            # Never the real adb: a connected device's settings must not be touched.
            (root / "adb").write_text('#!/bin/sh\necho "$@" >> adb-calls.log\n')
            (root / "adb").chmod(0o755)
            result = subprocess.run(
                ["sh", "scripts/run_base_android_smoke.sh"],
                cwd=root,
                env=os.environ | {"ADB": str(root / "adb")},
                capture_output=True,
                text=True,
                check=False,
            )
            calls = (root / "gradle-calls.log").read_text().splitlines()
            self.assertEqual(["build"], (root / "build-calls.log").read_text().splitlines())
            kept = list((root / "app/build/reports/androidSmokeLogs").rglob("TEST-mock.xml"))
            adb_log = root / "adb-calls.log"
            self.adb_calls = adb_log.read_text().splitlines() if adb_log.exists() else []
            return result, calls, kept

    def test_every_base_class_runs_in_its_own_invocation_and_keeps_evidence(self):
        result, calls, kept = self.run_driver()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(driver_classes(), calls)
        self.assertEqual(55, len(set(calls)))
        self.assertIn("com.ekkus.offlineytplayer.playback.PlaybackSessionBehaviorInstrumentedTest", calls)
        self.assertEqual(55, len(kept))
        self.assertIn("ANDROID_BASE_SMOKE_OK", result.stdout)

    def test_the_keyboard_setting_is_removed_once_even_when_its_class_fails(self):
        for failing in ("NONE", "AddKeyboardInstrumentedTest"):
            with self.subTest(failing=failing):
                self.run_driver(failing=failing)
                self.assertEqual(["shell settings delete secure show_ime_with_hard_keyboard"], self.adb_calls)

    def test_a_failing_class_does_not_stop_later_classes_but_fails_the_run(self):
        result, calls, _ = self.run_driver(failing="Rmd1501AndroidRuntimeFixtureInstrumentedTest")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(55, len(calls), "later classes must still run after a failure")
        self.assertIn("ANDROID_BASE_SMOKE_FAILURES Rmd1501AndroidRuntimeFixtureInstrumentedTest", result.stdout)

    def test_a_class_that_executes_no_tests_fails_the_run(self):
        result, calls, _ = self.run_driver(no_xml="ProductionRedactionBehaviorTest")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(55, len(calls))
        self.assertIn("ANDROID_BASE_SMOKE_NOT_EXECUTED com.ekkus.offlineytplayer.ui.ProductionRedactionBehaviorTest", result.stdout)

    def assert_split_av_fails(self, result, calls):
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(55, len(calls))
        self.assertIn("Rmd1502SplitAvOfflineInstrumentedTest", result.stdout.split("ANDROID_BASE_SMOKE_FAILURES")[1])
        self.assertNotIn("ANDROID_BASE_SMOKE_OK", result.stdout)

    def assert_method_line(self, result, status, method):
        self.assertIn(f"ANDROID_SMOKE_METHOD {status} {SPLIT}#{method}\n", result.stdout)

    def assert_counts(self, result, passed, skipped, failed, missing):
        self.assertIn(
            f"ANDROID_SMOKE_METHOD_COUNTS {SPLIT} "
            f"passed={passed} skipped={skipped} failed={failed} missing={missing}\n",
            result.stdout,
        )

    def test_both_split_av_methods_passed_passes_and_the_log_names_every_method(self):
        result, calls, _ = self.run_driver(split_outcomes={PLAYBACK: "passed", IDENTITY: "passed"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_method_line(result, "passed", PLAYBACK)
        self.assert_method_line(result, "passed", IDENTITY)
        self.assert_counts(result, 2, 0, 0, 0)

    def test_the_two_cold_start_phase_skips_pass_and_are_reported(self):
        result, _, _ = self.run_driver()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_method_line(result, "skipped", SEED)
        self.assert_method_line(result, "skipped", VERIFY)
        self.assert_counts(result, 2, 2, 0, 0)

    def test_identity_alone_does_not_pass_the_split_av_class(self):
        result, calls, _ = self.run_driver(split_outcomes={IDENTITY: "passed"})
        self.assert_split_av_fails(result, calls)
        self.assert_method_line(result, "missing", PLAYBACK)
        self.assert_counts(result, 1, 0, 0, 1)

    def test_a_skipped_split_av_playback_fails(self):
        result, calls, _ = self.run_driver(split_outcomes=SPLIT_OUTCOMES | {PLAYBACK: "skipped"})
        self.assert_split_av_fails(result, calls)
        self.assert_method_line(result, "skipped", PLAYBACK)
        self.assertIn(f"ANDROID_SMOKE_MISSING_REQUIRED_TEST {SPLIT}#{PLAYBACK}", result.stdout)

    def test_a_skipped_file_identity_check_fails(self):
        result, calls, _ = self.run_driver(split_outcomes=SPLIT_OUTCOMES | {IDENTITY: "skipped"})
        self.assert_split_av_fails(result, calls)
        self.assertIn(f"ANDROID_SMOKE_MISSING_REQUIRED_TEST {SPLIT}#{IDENTITY}", result.stdout)

    def test_a_failed_split_av_playback_fails_and_is_still_reported(self):
        result, calls, _ = self.run_driver(split_outcomes=SPLIT_OUTCOMES | {PLAYBACK: "failed"})
        self.assert_split_av_fails(result, calls)
        self.assert_method_line(result, "failed", PLAYBACK)
        self.assert_counts(result, 1, 2, 1, 0)

    def test_stale_split_av_results_do_not_pass(self):
        result, calls, _ = self.run_driver(no_xml="Rmd1502SplitAvOfflineInstrumentedTest", stale=True)
        self.assert_split_av_fails(result, calls)

    def test_malformed_split_av_results_fail(self):
        result, calls, _ = self.run_driver(malformed=True)
        self.assert_split_av_fails(result, calls)
        self.assertIn("ANDROID_SMOKE_UNREADABLE_RESULTS", result.stdout)

    def test_smoke_workflow_uses_the_driver_instead_of_a_comma_delimited_class_list(self):
        workflow = WORKFLOW.read_text()
        self.assertIn("sh scripts/run_base_android_smoke.sh", workflow)
        for value in re.findall(r"testInstrumentationRunnerArguments\.class=(\S+)", workflow):
            self.assertNotIn(",", value, f"comma-delimited class list runs only its first class: {value}")


if __name__ == "__main__":
    unittest.main()
