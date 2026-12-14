"""Exercise the base Android smoke driver without an emulator or Gradle download."""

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
ET.SubElement(suite, 'testcase', classname=name, name='runs')
ET.ElementTree(suite).write(root / 'TEST-mock.xml', encoding='unicode')
"""


def driver_classes() -> list[str]:
    return re.findall(r"^\s+(com\.ekkus\.offlineytplayer\.[\w.]+)(?: \\)?$", DRIVER.read_text(), re.M)


class BaseSmokeDriverTests(unittest.TestCase):
    def run_driver(self, failing: str = "NONE", no_xml: str = "NONE"):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / "scripts"
            scripts.mkdir()
            shutil.copy2(DRIVER, scripts / DRIVER.name)
            shutil.copy2(CHECKER, scripts / CHECKER.name)
            (scripts / "summarize_android_test_failures.py").write_text("print('summary')\n")
            (root / "gradlew").write_text(FAKE_GRADLEW, encoding="utf-8")
            (root / "gradlew").chmod(0o755)
            (scripts / "run_instrumentation_class.py").write_text(
                FAKE_RUNNER.replace("__FAILING__", failing).replace("__NO_XML__", no_xml),
                encoding="utf-8",
            )
            result = subprocess.run(
                ["sh", "scripts/run_base_android_smoke.sh"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            calls = (root / "gradle-calls.log").read_text().splitlines()
            self.assertEqual(["build"], (root / "build-calls.log").read_text().splitlines())
            kept = list((root / "app/build/reports/androidSmokeLogs").rglob("TEST-mock.xml"))
            return result, calls, kept

    def test_every_base_class_runs_in_its_own_invocation_and_keeps_evidence(self):
        result, calls, kept = self.run_driver()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(driver_classes(), calls)
        self.assertEqual(20, len(set(calls)))
        self.assertIn("com.ekkus.offlineytplayer.playback.PlaybackSessionBehaviorInstrumentedTest", calls)
        self.assertEqual(20, len(kept))
        self.assertIn("ANDROID_BASE_SMOKE_OK", result.stdout)

    def test_a_failing_class_does_not_stop_later_classes_but_fails_the_run(self):
        result, calls, _ = self.run_driver(failing="Rmd1501AndroidRuntimeFixtureInstrumentedTest")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(20, len(calls), "later classes must still run after a failure")
        self.assertIn("ANDROID_BASE_SMOKE_FAILURES Rmd1501AndroidRuntimeFixtureInstrumentedTest", result.stdout)

    def test_a_class_that_executes_no_tests_fails_the_run(self):
        result, calls, _ = self.run_driver(no_xml="ProductionRedactionBehaviorTest")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(20, len(calls))
        self.assertIn("ANDROID_BASE_SMOKE_NOT_EXECUTED com.ekkus.offlineytplayer.ui.ProductionRedactionBehaviorTest", result.stdout)

    def test_smoke_workflow_uses_the_driver_instead_of_a_comma_delimited_class_list(self):
        workflow = WORKFLOW.read_text()
        self.assertIn("sh scripts/run_base_android_smoke.sh", workflow)
        for value in re.findall(r"testInstrumentationRunnerArguments\.class=(\S+)", workflow):
            self.assertNotIn(",", value, f"comma-delimited class list runs only its first class: {value}")


if __name__ == "__main__":
    unittest.main()
