"""Exercise the audio-language process-death driver against a fake adb."""

import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

REPO = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO / "scripts"))
import run_audio_language_process_death as driver  # noqa: E402

# One simulated device. Its state lives in files beside it, as each adb call is a new process.
FAKE_ADB = r'''#!/usr/bin/env python3
import json, os, pathlib, sys, time
root = pathlib.Path(os.environ["FAKE_ADB_DIR"])
config = json.loads((root / "config.json").read_text())
with (root / "calls").open("a") as out:
    out.write(json.dumps(sys.argv[1:]) + "\n")
state, pid_file = root / "state", root / "pid"
args = sys.argv[1:]
if args[0] == "install":
    print("Success")
    sys.exit(0)
if args[0] != "shell":
    sys.exit(0)
command = args[1]
words = command.split()
if command.startswith("getprop"):
    print(config.get("qemu", "1"))
elif words[0] == "pidof":
    if pid_file.exists():
        print(pid_file.read_text())
    else:
        sys.exit(1)
elif words[:2] == ["am", "force-stop"]:
    if not config.get("survives_force_stop"):
        pid_file.unlink(missing_ok=True)
elif words[0] == "run-as":
    if words[2] == "cat":
        if not state.exists():
            sys.exit(1)
        print(state.read_text(), end="")
    elif words[2] == "ls":
        sys.exit(1 if (root / "deleted").exists() or config.get("no_file") else 0)
    elif words[2] == "rm" and not config.get("undeletable"):
        (root / "deleted").touch()
elif words[:2] == ["am", "instrument"]:
    phase = words[words.index("rmdAudioPhase") + 1]
    method = words[words.index("class") + 1].split("#")[1]
    behavior = config.get("phases", {}).get(phase, "good")
    killed = phase in ("seed", "remove", "verify-removed")
    def status(code):
        print(f"INSTRUMENTATION_STATUS: class=T\nINSTRUMENTATION_STATUS: test={method}")
        print(f"INSTRUMENTATION_STATUS_CODE: {code}", flush=True)
    def finish(code):
        status(code)
        print("INSTRUMENTATION_CODE: -1")
    if behavior != "no-tests":
        status(1)
    if behavior == "skipped":
        finish(-4)
    elif behavior == "failed":
        finish(-2)
    elif behavior == "no-tests":
        print("INSTRUMENTATION_CODE: -1")
    else:
        pid = 100 if behavior == "same-pid" else 100 + len(state.read_text().splitlines() if state.exists() else [])
        if behavior != "unrecorded":
            with state.open("a") as out:
                out.write(f"{phase} {pid}\n")
        if not killed:
            finish(0)
        else:
            pid_file.write_text(str(pid + 1 if behavior == "other-process" else pid))
            if behavior == "returns":
                finish(0)
                sys.stdout.flush()
            while pid_file.exists():
                time.sleep(0.02)
            print("INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0")
'''


class ProcessDeathDriverTest(unittest.TestCase):
    def run_driver(self, serial="emulator-5570", **config):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "config.json").write_text(json.dumps(config))
            adb = root / "adb"
            adb.write_text(FAKE_ADB)
            adb.chmod(0o755)
            apk = root / "app.apk"
            apk.touch()
            environment = {"ADB": str(adb), "FAKE_ADB_DIR": str(root), "ANDROID_SERIAL": serial}
            output = io.StringIO()
            with mock.patch.dict(os.environ, environment), mock.patch.multiple(
                driver,
                APP_APK=apk,
                TEST_APK=apk,
                REPORTS=root / "reports",
                POLL_SECONDS=0.02,
                NETWORK_SETTLE_SECONDS=0,
                PHASE_TIMEOUT_SECONDS=20,
            ), contextlib.redirect_stdout(output):
                if "survives_force_stop" in config:
                    with mock.patch.object(driver.time, "monotonic", side_effect=range(0, 10_000, 20)):
                        code = driver.main()
                else:
                    code = driver.main()
            calls_file = root / "calls"
            calls = [json.loads(line) for line in calls_file.read_text().splitlines()] if calls_file.exists() else []
            return code, output.getvalue(), calls

    def assert_failed(self, phase, reason, **config):
        code, output, calls = self.run_driver(**config)
        self.assertEqual(1, code, output)
        self.assertIn(f"AUDIO_PROCESS_DEATH_FAILED phase={phase}: ", output)
        self.assertIn(reason, output)
        self.assertNotIn("AUDIO_PROCESS_DEATH_OK", output)
        # The device is left online and without the app.
        self.assertIn(["shell", "cmd connectivity airplane-mode disable"], calls[-8:])
        self.assertEqual("uninstall", calls[-1][0])

    def test_runs_every_phase_in_order_in_its_own_process(self):
        code, output, calls = self.run_driver()

        self.assertEqual(0, code, output)
        self.assertIn("AUDIO_PROCESS_DEATH_OK phases=5 pids=100,101,102,103,104", output)
        instrumented = [c[1] for c in calls if c[0] == "shell" and c[1].startswith("am instrument")]
        self.assertEqual(
            [f"#{phase.method} " for phase in driver.PHASES],
            [command[command.index("#"):command.index(" ", command.index("#")) + 1] for command in instrumented],
        )
        self.assertEqual(
            ["false", "true", "true", "true", "true"],
            [command.split("rmdNetworkDisabled ")[1].split()[0] for command in instrumented],
        )

    def test_the_language_file_is_deleted_between_the_last_two_processes(self):
        code, output, calls = self.run_driver()

        self.assertEqual(0, code, output)
        shells = [c[1] for c in calls if c[0] == "shell"]
        removal = shells.index(f"run-as {driver.APP_PACKAGE} rm {driver.SELECTED_LANGUAGE_FILE}")
        instrumented = [i for i, command in enumerate(shells) if command.startswith("am instrument")]
        self.assertTrue(instrumented[3] < removal < instrumented[4])
        self.assertIn(f"am force-stop {driver.APP_PACKAGE}", shells[instrumented[3]:removal])

    def test_a_skipped_phase_fails(self):
        self.assert_failed("verify-restored", "skipped or failed", phases={"verify-restored": "skipped"})

    def test_a_failed_phase_fails(self):
        self.assert_failed("verify-missing", "test status -2", phases={"verify-missing": "failed"})

    def test_a_phase_that_runs_no_test_fails(self):
        self.assert_failed("verify-restored", "expected to run", phases={"verify-restored": "no-tests"})

    def test_a_phase_that_passes_without_recording_itself_fails(self):
        self.assert_failed("verify-restored", "without recording", phases={"verify-restored": "unrecorded"})

    def test_a_killed_phase_that_is_skipped_or_fails_is_reported(self):
        for behavior in ("skipped", "failed"):
            with self.subTest(behavior):
                self.assert_failed("seed", "ended before the phase was ready", phases={"seed": behavior})

    def test_a_killed_phase_must_still_be_running_when_stopped(self):
        # Ready, but its test had returned before the force-stop: nothing live was killed.
        self.assert_failed("remove", "not still running", phases={"remove": "returns"})

    def test_the_recorded_process_must_be_the_apps(self):
        self.assert_failed("seed", "the app's processes are", phases={"seed": "other-process"})

    def test_a_reused_process_id_fails(self):
        self.assert_failed("verify-restored", "already ran", phases={"verify-restored": "same-pid"})

    def test_an_app_that_survives_force_stop_fails(self):
        self.assert_failed("seed", "still running after force-stop", survives_force_stop=True)

    def test_a_file_that_cannot_be_deleted_fails(self):
        self.assert_failed("verify-missing", "could not delete", undeletable=True)

    def test_a_missing_file_to_delete_fails(self):
        self.assert_failed("verify-missing", "nothing to delete", no_file=True)

    def test_refuses_without_a_serial_or_on_a_real_phone(self):
        for arguments in ({"serial": ""}, {"qemu": ""}):
            with self.subTest(arguments):
                code, output, calls = self.run_driver(**arguments)
                self.assertEqual(1, code)
                self.assertIn("AUDIO_PROCESS_DEATH_REFUSED", output)
                self.assertFalse([c for c in calls if c[0] in ("install", "uninstall")])


if __name__ == "__main__":
    unittest.main()
