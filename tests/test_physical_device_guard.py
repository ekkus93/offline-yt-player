"""The shell scripts that install or uninstall by themselves refuse a physical device."""

import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
SCRIPTS = REPO / "scripts"
REAL = "com.ekkus.offlineytplayer"
FLAG = "--allow-uninstall-on-physical-device"
# Each script, and a command that shows it got past the guard.
GUARDED = {
    "run_android_api_matrix.sh": "gradlew --no-daemon :app:connectedDebugAndroidTest",
    "run_android_fgs_uidt_qualification.sh": "adb install -r",
    "run_android_os_network_e2e.sh": "gradlew --no-daemon :app:assembleDebug",
}
READ_ONLY = ("adb devices", "adb shell getprop ")

FAKE_ADB = """#!/bin/sh
[ "$1" = "-s" ] && shift 2
echo "adb $*" >> "$FAKE_CALLS"
case "$*" in
    devices) printf 'List of devices attached\\n'; for d in $FAKE_DEVICES; do printf '%s\\tdevice\\n' "$d"; done ;;
    "shell getprop ro.kernel.qemu;"*) printf '%s\\n\\n\\n' "$FAKE_QEMU" ;;
    "shell getprop ro.build.version.sdk") echo 35 ;;
    "shell getprop sys.boot_completed") echo 1 ;;
    "shell service check "*) echo "Service $4: found" ;;
esac
"""


class GuardedShellScriptTests(unittest.TestCase):
    def run_script(self, name, *args, serial="R5TESTPHONE", qemu="", devices="R5TESTPHONE"):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts").mkdir()
            for source in (name, "physical_device_guard.py", "android_metered_network_policy.sh"):
                shutil.copy2(SCRIPTS / source, root / "scripts")
            apk = root / "app/build/outputs/apk/debug/app-debug.apk"
            apk.parent.mkdir(parents=True)
            apk.touch()
            bin_dir = root / "bin"
            bin_dir.mkdir()
            tools = {
                bin_dir / "adb": FAKE_ADB,
                bin_dir / "sleep": "#!/bin/sh\n",
                root / "gradlew": '#!/bin/sh\necho "gradlew $*" >> "$FAKE_CALLS"\nexit 1\n',
            }
            for path, text in tools.items():
                path.write_text(text)
                path.chmod(0o755)
            env = {k: v for k, v in os.environ.items() if k not in ("ADB", "ANDROID_SERIAL")}
            env.update(
                PATH=f"{bin_dir}{os.pathsep}{env['PATH']}", FAKE_CALLS=str(root / "calls"),
                FAKE_QEMU=qemu, FAKE_DEVICES=devices, EXPECTED_ANDROID_API="35",
            )
            if serial:
                env["ANDROID_SERIAL"] = serial
            result = subprocess.run(
                ["bash", f"scripts/{name}", *args], cwd=root, env=env, capture_output=True, text=True,
                check=False, timeout=60,
            )
            calls = root / "calls"
            return result, calls.read_text().splitlines() if calls.exists() else []

    def assert_refused(self, result, calls):
        self.assertNotEqual(0, result.returncode)
        self.assertIn("REFUSED", result.stderr)
        self.assertEqual([], [c for c in calls if not c.startswith(READ_ONLY)])

    def assert_proceeded(self, name, result, calls):
        self.assertNotIn("REFUSED", result.stderr)
        self.assertTrue(any(c.startswith(GUARDED[name]) for c in calls), f"{calls}\n{result.stderr}")

    def test_a_physical_device_is_refused(self):
        for name in GUARDED:
            with self.subTest(name):
                result, calls = self.run_script(name)
                self.assert_refused(result, calls)
                self.assertIn(REAL, result.stderr)

    def test_no_serial_with_two_devices_is_refused(self):
        for name in GUARDED:
            with self.subTest(name):
                self.assert_refused(*self.run_script(name, serial="", qemu="1", devices="emulator-5554 R5TESTPHONE"))

    def test_an_emulator_proceeds_with_or_without_a_serial(self):
        for name in GUARDED:
            for serial in ("emulator-5554", ""):
                with self.subTest(name, serial=serial):
                    self.assert_proceeded(name, *self.run_script(name, serial=serial, qemu="1", devices="emulator-5554"))

    def test_the_override_proceeds_on_a_physical_device(self):
        for name in GUARDED:
            with self.subTest(name):
                self.assert_proceeded(name, *self.run_script(name, FLAG))

    def test_other_arguments_are_rejected_before_the_device_is_read(self):
        for name in GUARDED:
            with self.subTest(name):
                result, calls = self.run_script(name, "--help", qemu="1")
                self.assertEqual(2, result.returncode)
                self.assertEqual([], calls)


class SmokeDriverOverrideTests(unittest.TestCase):
    def test_drivers_forward_their_arguments_to_the_runner(self):
        for name in ("run_base_android_smoke.sh", "run_required_android_smoke.sh", "run_fixture_source_android_test.sh"):
            with self.subTest(name), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root / "scripts").mkdir()
                shutil.copy2(SCRIPTS / name, root / "scripts")
                (root / "scripts/run_instrumentation_class.py").write_text(
                    "import sys\nopen('runner-args', 'a').write(' '.join(sys.argv[3:]) + '\\n')\nsys.exit(1)\n"
                )
                (root / "gradlew").write_text("#!/bin/sh\n")
                (root / "gradlew").chmod(0o755)
                subprocess.run(["sh", f"scripts/{name}", FLAG], cwd=root, capture_output=True, check=False)
                self.assertEqual({FLAG}, set((root / "runner-args").read_text().splitlines()))


class GuardHelpTests(unittest.TestCase):
    def test_the_helper_documents_the_override(self):
        result = subprocess.run(
            [sys.executable, str(SCRIPTS / "physical_device_guard.py"), "--help"],
            capture_output=True, text=True, check=False,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(FLAG, result.stdout)


if __name__ == "__main__":
    unittest.main()
