"""Exercise the Gradle-free instrumentation runner against a fake adb."""

import json
import os
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
RUNNER = REPO / "scripts/run_instrumentation_class.py"
sys.path.insert(0, str(REPO / "scripts"))
import run_instrumentation_class as runner  # noqa: E402

PASS_OUTPUT = """INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS: test=first
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS: test=first
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_RESULT: stream=

Time: 0.5

OK (1 test)


INSTRUMENTATION_CODE: -1
"""

FAILURE_OUTPUT = """INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: test=first
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: expected:<1> but was:<2>
\tat org.junit.Assert.fail(Assert.java:89)
INSTRUMENTATION_STATUS: test=first
INSTRUMENTATION_STATUS_CODE: -2
INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: test=ignoredOne
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: test=ignoredOne
INSTRUMENTATION_STATUS_CODE: -3
INSTRUMENTATION_RESULT: stream=
FAILURES!!!
INSTRUMENTATION_CODE: -1
"""

CRASH_OUTPUT = """INSTRUMENTATION_STATUS: class=com.example.ATest
INSTRUMENTATION_STATUS: test=first
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_RESULT: shortMsg=Process crashed.
INSTRUMENTATION_CODE: 0
"""

FAKE_ADB = """#!/usr/bin/env python3
import json, os, pathlib, sys
state = pathlib.Path(os.environ['FAKE_ADB_STATE'])
config = json.loads(state.read_text())
calls = pathlib.Path(os.environ['FAKE_ADB_CALLS'])
with calls.open('a') as out:
    out.write(json.dumps(sys.argv[1:]) + '\\n')
args = sys.argv[1:]
if args[0] == 'install':
    if config.get('install_fails'):
        print('Performing Streamed Install')
        print('adb: failed to install: INSTALL_FAILED_VERIFICATION_FAILURE', file=sys.stderr)
        sys.exit(1)
    print('Performing Streamed Install\\nSuccess')
elif args[0] == 'shell':
    print(config['output'], end='')
elif args[0] == 'uninstall':
    print('Success')
"""


class InstrumentationParserTests(unittest.TestCase):
    def test_passing_run(self):
        run = runner.parse_instrumentation(PASS_OUTPUT)
        self.assertTrue(run.completed)
        self.assertEqual([("com.example.ATest", "first", runner.OK)], [(t.class_name, t.name, t.status) for t in run.tests])

    def test_failure_keeps_multiline_stack_and_ignored_tests_are_skipped(self):
        run = runner.parse_instrumentation(FAILURE_OUTPUT)
        self.assertTrue(run.completed)
        first, ignored = run.tests
        self.assertEqual(runner.FAILURE, first.status)
        self.assertIn("expected:<1> but was:<2>", first.stack)
        self.assertIn("Assert.java:89", first.stack)
        self.assertEqual(runner.IGNORED, ignored.status)

    def test_process_crash_marks_the_running_test_failed(self):
        run = runner.parse_instrumentation(CRASH_OUTPUT)
        self.assertFalse(run.completed)
        self.assertEqual("Process crashed.", run.problem)
        self.assertEqual(runner.ERROR, run.tests[0].status)
        self.assertIn("Process crashed.", run.tests[0].stack)

    def test_output_without_a_result_is_incomplete(self):
        run = runner.parse_instrumentation("")
        self.assertFalse(run.completed)
        self.assertEqual([], run.tests)


class RunnerCommandTests(unittest.TestCase):
    def run_runner(self, output: str, install_fails: bool = False, test_class: str = "com.example.ATest"):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for apk in (runner.APP_APK, runner.TEST_APK):
                (root / apk).parent.mkdir(parents=True, exist_ok=True)
                (root / apk).write_bytes(b"apk")
            adb = root / "fake-adb"
            adb.write_text(FAKE_ADB)
            adb.chmod(0o755)
            state = root / "state.json"
            state.write_text(json.dumps({"output": output, "install_fails": install_fails}))
            env = dict(os.environ, ADB=str(adb), FAKE_ADB_STATE=str(state), FAKE_ADB_CALLS=str(root / "calls.log"), ANDROID_SERIAL="emu-1")
            result = subprocess.run(
                [sys.executable, str(RUNNER), "--class", test_class], cwd=root, env=env, capture_output=True, text=True, check=False
            )
            calls = [json.loads(line) for line in (root / "calls.log").read_text().splitlines()]
            reports = list((root / runner.RESULTS_DIR).glob("*.xml")) if (root / runner.RESULTS_DIR).exists() else []
            xml = ET.parse(reports[0]).getroot() if reports else None
            return result, calls, xml

    def test_mirrors_gradle_install_instrument_and_uninstall_commands(self):
        result, calls, xml = self.run_runner(PASS_OUTPUT, test_class="com.example.ATest#first")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(
            [
                ["uninstall", "com.ekkus.offlineytplayer"],
                ["uninstall", "com.ekkus.offlineytplayer.test"],
                ["install", "-t", "--user", "0", "app/build/outputs/apk/debug/app-debug.apk"],
                ["install", "-t", "-g", "--user", "0", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"],
                [
                    "shell",
                    "am instrument -r -w -e class com.example.ATest#first -e additionalTestOutputDir "
                    "/sdcard/Android/media/com.ekkus.offlineytplayer/additional_test_output "
                    "com.ekkus.offlineytplayer.test/androidx.test.runner.AndroidJUnitRunner",
                ],
                ["uninstall", "com.ekkus.offlineytplayer"],
                ["uninstall", "com.ekkus.offlineytplayer.test"],
            ],
            calls,
        )
        cases = [(c.get("classname"), c.get("name")) for c in xml.iter("testcase")]
        self.assertEqual([("com.example.ATest", "first")], cases)

    def test_test_failure_exits_nonzero_and_records_failure_and_skip(self):
        result, _, xml = self.run_runner(FAILURE_OUTPUT)
        self.assertEqual(1, result.returncode)
        self.assertIn("ANDROID_INSTRUMENT_FAILED com.example.ATest#first", result.stdout)
        failing = [c for c in xml.iter("testcase") if c.find("failure") is not None]
        skipped = [c for c in xml.iter("testcase") if c.find("skipped") is not None]
        self.assertEqual(["first"], [c.get("name") for c in failing])
        self.assertEqual(["ignoredOne"], [c.get("name") for c in skipped])

    def test_crash_exits_nonzero(self):
        result, _, xml = self.run_runner(CRASH_OUTPUT)
        self.assertEqual(1, result.returncode)
        self.assertIn("ANDROID_INSTRUMENT_INCOMPLETE Process crashed.", result.stdout)
        self.assertIsNotNone(xml)

    def test_install_failure_writes_no_xml_and_still_uninstalls(self):
        result, calls, xml = self.run_runner(PASS_OUTPUT, install_fails=True)
        self.assertEqual(1, result.returncode)
        self.assertIn("Failed to install APK", result.stdout)
        self.assertIsNone(xml)
        self.assertNotIn("shell", [c[0] for c in calls])
        self.assertEqual(["uninstall", "com.ekkus.offlineytplayer.test"], calls[-1])

    def test_comma_delimited_class_lists_are_refused(self):
        result = subprocess.run(
            [sys.executable, str(RUNNER), "--class", "a.B,a.C"], capture_output=True, text=True, check=False
        )
        self.assertEqual(2, result.returncode)


if __name__ == "__main__":
    unittest.main()
