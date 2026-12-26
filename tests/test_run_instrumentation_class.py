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
pinned = os.environ.get('ANDROID_SERIAL')
with calls.with_name('serials.log').open('a') as out:
    out.write(json.dumps([args[0], pinned]) + '\\n')
if args[0] == '-s':
    args = args[2:]
if args[0] == 'devices':
    print('List of devices attached')
    for serial in config.get('devices', ['emulator-5554']):
        print(serial + '\\tdevice')
elif args[0] == 'shell' and args[1].startswith('getprop '):
    if config.get('getprop_fails'):
        print('adb: device offline', file=sys.stderr)
        sys.exit(1)
    props = config.get('props', {'ro.kernel.qemu': '1'})
    for command in args[1].split(';'):
        print(props.get(command.split()[1], ''))
elif args[0] == 'install':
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
            calls = [c for c in calls if "getprop " not in c[-1]]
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


REAL = "com.ekkus.offlineytplayer"
FLAG = "--allow-uninstall-on-physical-device"
PHONE = {"ro.hardware": "exynos1380"}
PROPERTY_QUERY = "getprop ro.kernel.qemu; getprop ro.boot.qemu; getprop ro.hardware"


class PhysicalDeviceGuardTests(unittest.TestCase):
    def run_runner(self, *args, serial="R5TESTPHONE", suffix="", apk_id=None, **config):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for apk in (runner.APP_APK, runner.TEST_APK):
                (root / apk).parent.mkdir(parents=True, exist_ok=True)
                (root / apk).write_bytes(b"apk")
            if apk_id:
                metadata = {"applicationId": apk_id}
                (root / runner.APP_APK.parent / "output-metadata.json").write_text(json.dumps(metadata))
            adb = root / "fake-adb"
            adb.write_text(FAKE_ADB)
            adb.chmod(0o755)
            (root / "state.json").write_text(json.dumps({"output": PASS_OUTPUT, **config}))
            env = {k: v for k, v in os.environ.items() if k not in ("ANDROID_SERIAL", "OYP_APPLICATION_ID_SUFFIX")}
            env.update(
                ADB=str(adb), FAKE_ADB_STATE=str(root / "state.json"), FAKE_ADB_CALLS=str(root / "calls.log"),
                OYP_APPLICATION_ID_SUFFIX=suffix,
            )
            if serial:
                env["ANDROID_SERIAL"] = serial
            result = subprocess.run(
                [sys.executable, str(RUNNER), "--class", "com.example.ATest", *args],
                cwd=root, env=env, capture_output=True, text=True, check=False,
            )

            def lines(name):
                path = root / name
                return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

            self.serials = lines("serials.log")
            self.reports = sorted(p.name for p in (root / runner.RESULTS_DIR).glob("*.xml"))
            return result, lines("calls.log")

    def assert_refused(self, result, calls):
        output = result.stdout + result.stderr
        self.assertNotEqual(0, result.returncode, output)
        self.assertIn("REFUSED", output)
        for call in calls:
            call = call[2:] if call[0] == "-s" else call
            self.assertTrue(call == ["devices"] or call == ["shell", PROPERTY_QUERY], call)

    def assert_ran(self, result, calls, package=REAL):
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(["uninstall", package], calls)
        self.assertNotIn("REFUSED", result.stdout + result.stderr)

    def test_each_emulator_property_identifies_an_emulator(self):
        for props in ({"ro.kernel.qemu": "1"}, {"ro.boot.qemu": "1"}, {"ro.hardware": "ranchu"}, {"ro.hardware": "goldfish"}):
            with self.subTest(props):
                result, calls = self.run_runner(serial="emulator-5554", props=props)
                self.assert_ran(result, calls)
                self.assertEqual(["-s", "emulator-5554", "shell", PROPERTY_QUERY], calls[0])
                self.assertEqual(1, sum("getprop " in c[-1] for c in calls))
                self.assertEqual("", result.stderr)

    def test_a_physical_device_with_the_real_id_is_refused_before_any_change(self):
        result, calls = self.run_runner(props=PHONE)
        self.assert_refused(result, calls)
        message = result.stdout + result.stderr
        for text in ("R5TESTPHONE", REAL, "uninstall", "Library", "scripts/run_a54_acceptance.sh"):
            self.assertIn(text, message)

    def test_an_emulator_looking_serial_is_not_proof(self):
        self.assert_refused(*self.run_runner(serial="emulator-5554", props=PHONE))

    def test_a_failed_property_check_refuses(self):
        self.assert_refused(*self.run_runner(serial="emulator-5554", getprop_fails=True))

    def test_the_bench_id_runs_on_a_physical_device(self):
        result, calls = self.run_runner(suffix=".bench", props=PHONE, apk_id=REAL + ".bench")
        self.assert_ran(result, calls, REAL + ".bench")
        self.assertNotIn(["uninstall", REAL], calls)

    def test_an_apk_built_with_the_real_id_is_not_installed_on_a_phone_under_a_suffix(self):
        self.assert_refused(*self.run_runner(suffix=".bench", props=PHONE, apk_id=REAL))

    def test_the_override_flag_runs_on_a_physical_device(self):
        self.assert_ran(*self.run_runner(FLAG, props=PHONE))

    def test_the_override_is_in_the_help(self):
        result = subprocess.run([sys.executable, str(RUNNER), "--help"], capture_output=True, text=True, check=False)
        self.assertIn(FLAG, result.stdout)

    def test_no_serial_with_two_devices_is_refused_whatever_the_id_or_override(self):
        two = ["emulator-5554", "R5TESTPHONE"]
        for args, suffix in (((), ""), ((), ".bench"), ((FLAG,), "")):
            with self.subTest(args=args, suffix=suffix):
                result, calls = self.run_runner(*args, serial=None, suffix=suffix, devices=two)
                self.assert_refused(result, calls)
                self.assertIn("ANDROID_SERIAL", result.stdout + result.stderr)

    def test_no_serial_with_one_emulator_runs_and_pins_that_emulator(self):
        result, calls = self.run_runner(serial=None, devices=["emulator-5556"])
        self.assert_ran(result, calls)
        changes = [pinned for verb, pinned in self.serials if verb not in ("devices", "-s")]
        self.assertEqual({"emulator-5556"}, set(changes))
        # The report keeps the name it had before the serial was resolved.
        self.assertEqual(["TEST-device.xml"], self.reports)


if __name__ == "__main__":
    unittest.main()
