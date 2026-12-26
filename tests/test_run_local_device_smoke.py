"""Exercise the local-device smoke wrapper with a fake adb and a fake smoke driver."""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
WRAPPER = REPO / "scripts/run_local_device_smoke.sh"

FAKE_ADB = """#!/bin/sh
# Records calls; keeps system settings in files under ./settings.
echo "$*" >> adb-calls.log
[ "$1" = "-s" ] && shift 2
case "$1" in
    get-state) echo device ;;
    shell)
        shift
        mkdir -p settings
        # The guard passes its three property reads as one argument.
        set -- $*
        case "$1 $2 $3" in
            "settings get system") cat "settings/$4" 2>/dev/null || echo null ;;
            "settings put system") echo "$5" > "settings/$4" ;;
            "settings delete system") rm -f "settings/$4" ;;
            "getprop ro.kernel.qemu;"*) echo "${FAKE_QEMU-1}" ;;
            *) echo fake ;;
        esac ;;
esac
"""


class LocalDeviceSmokeWrapperTests(unittest.TestCase):
    def run_wrapper(self, *args, serial="emulator-5560", driver_exit=0, settings=None, extra_env=None):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts").mkdir()
            shutil.copy2(WRAPPER, root / "scripts" / WRAPPER.name)
            shutil.copy2(WRAPPER.parent / "physical_device_guard.py", root / "scripts")
            (root / "scripts/run_required_android_smoke.sh").write_text(
                "#!/bin/sh\n"
                "echo \"retries=$ANDROID_SMOKE_INSTALL_RETRIES serial=$ANDROID_SERIAL\" > driver.log\n"
                "echo \"$*\" > driver-args\n"
                "cp settings/user_rotation driver-user-rotation 2>/dev/null || true\n"
                "cp settings/accelerometer_rotation driver-accelerometer 2>/dev/null || true\n"
                f"exit {driver_exit}\n"
            )
            adb = root / "fake-adb"
            adb.write_text(FAKE_ADB)
            adb.chmod(0o755)
            (root / "settings").mkdir()
            for key, value in (settings or {}).items():
                (root / "settings" / key).write_text(value + "\n")
            env = {k: v for k, v in os.environ.items() if k not in ("ANDROID_SERIAL", "ANDROID_SMOKE_INSTALL_RETRIES")}
            env["ADB"] = str(adb)
            if serial:
                env["ANDROID_SERIAL"] = serial
            env.update(extra_env or {})
            result = subprocess.run(
                ["sh", "scripts/run_local_device_smoke.sh", *args],
                cwd=root, env=env, capture_output=True, text=True, check=False,
            )

            def read(name):
                path = root / name
                return path.read_text().strip() if path.exists() else None

            state = {
                "driver": read("driver.log"),
                "driver_args": read("driver-args"),
                "driver_user_rotation": read("driver-user-rotation"),
                "driver_accelerometer": read("driver-accelerometer"),
                "user_rotation": read("settings/user_rotation"),
                "accelerometer_rotation": read("settings/accelerometer_rotation"),
                "adb_calls": read("adb-calls.log") or "",
            }
            return result, state

    def test_requires_a_pinned_serial(self):
        result, state = self.run_wrapper(serial=None)
        self.assertEqual(2, result.returncode)
        self.assertIsNone(state["driver"])

    def test_portrait_run_pins_rotation_enables_retries_and_restores_settings(self):
        result, state = self.run_wrapper(settings={"accelerometer_rotation": "1", "user_rotation": "3"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("retries=2 serial=emulator-5560", state["driver"])
        self.assertEqual("0", state["driver_accelerometer"])
        self.assertEqual("0", state["driver_user_rotation"])
        self.assertEqual("1", state["accelerometer_rotation"])
        self.assertEqual("3", state["user_rotation"])
        self.assertIn("KEYCODE_HOME", state["adb_calls"])
        self.assertTrue(all(line.startswith("-s emulator-5560 ") for line in state["adb_calls"].splitlines()))

    def test_landscape_stress_pass_forces_sideways_rotation(self):
        result, state = self.run_wrapper("--landscape", settings={"accelerometer_rotation": "1", "user_rotation": "0"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("1", state["driver_user_rotation"])
        self.assertEqual("0", state["user_rotation"])
        self.assertEqual("1", state["accelerometer_rotation"])

    def test_settings_are_restored_when_the_suite_fails(self):
        result, state = self.run_wrapper(driver_exit=1, settings={"accelerometer_rotation": "1", "user_rotation": "0"})
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("LOCAL_SMOKE_OK", result.stdout)
        self.assertEqual("1", state["accelerometer_rotation"])
        self.assertEqual("0", state["user_rotation"])

    def test_unset_settings_are_deleted_again_rather_than_left_pinned(self):
        result, state = self.run_wrapper()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIsNone(state["user_rotation"])
        self.assertIsNone(state["accelerometer_rotation"])

    def test_retry_count_can_be_overridden(self):
        result, state = self.run_wrapper(extra_env={"ANDROID_SMOKE_INSTALL_RETRIES": "0"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("retries=0 serial=emulator-5560", state["driver"])

    def test_refuses_a_physical_device_before_changing_it(self):
        result, state = self.run_wrapper(serial="R5TESTPHONE", extra_env={"FAKE_QEMU": ""})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("REFUSED", result.stderr)
        self.assertIsNone(state["driver"])
        self.assertNotIn("settings", state["adb_calls"])
        self.assertNotIn("input", state["adb_calls"])

    def test_the_override_reaches_the_driver_only_when_given(self):
        flag = "--allow-uninstall-on-physical-device"
        result, state = self.run_wrapper()
        self.assertEqual("", state["driver_args"], result.stderr)
        result, state = self.run_wrapper(flag, "--landscape", serial="R5TESTPHONE", extra_env={"FAKE_QEMU": ""})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(flag, state["driver_args"])
        self.assertEqual("1", state["driver_user_rotation"])

    def test_rejects_unknown_arguments(self):
        result, state = self.run_wrapper("--sideways")
        self.assertEqual(2, result.returncode)
        self.assertIsNone(state["driver"])


if __name__ == "__main__":
    unittest.main()
