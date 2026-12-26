#!/usr/bin/env python3
"""Run the audio-language process-death phases on an emulator (FIX-15).

Each phase of AudioLanguagesProcessDeathInstrumentedTest runs in its own app process on one
library. The host takes the device offline, deletes a file between processes where a phase needs
it, and force-stops the app: for most phases while the test is still running, so that nothing is
torn down first. A phase proves itself by appending "<phase> <pid>" to a file in the app's data;
a phase that is skipped, fails or ends without that line fails the run.

The APKs must already be built. The app is uninstalled before and after, which deletes its data,
so ANDROID_SERIAL must be set and must name an emulator.
"""

from __future__ import annotations

import os
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path

from physical_device_guard import PROPERTIES, is_emulator
from run_instrumentation_class import (
    APP_APK,
    APP_PACKAGE,
    OK,
    RUNNER,
    TEST_APK,
    RunResult,
    adb,
    parse_instrumentation,
    uninstall_both,
)

TEST_CLASS = f"{APP_PACKAGE}.ui.AudioLanguagesProcessDeathInstrumentedTest"
STATE_FILE = "files/audio-process-death.state"
# The language file verify-removed leaves selected, deleted before the phase that expects it gone.
SELECTED_LANGUAGE_FILE = "files/items/audio-languages-process-death/audio/de.1.webm"
REPORTS = Path("app/build/reports/audioProcessDeath")
PHASE_TIMEOUT_SECONDS = 600.0
POLL_SECONDS = 1.0
NETWORK_SETTLE_SECONDS = 3.0


@dataclass(frozen=True)
class Phase:
    name: str
    method: str
    # Force-stopped while the test is still running, rather than left to finish.
    killed: bool
    offline: bool
    delete_first: str | None = None


PHASES = (
    Phase("seed", "seedChoosesALanguageAndAwaitsProcessDeath", killed=True, offline=False),
    Phase("verify-restored", "verifyRestoresTheLanguagePositionAndChangeOutcomesOffline", killed=False, offline=True),
    Phase("remove", "removeTheSelectedLanguageAndAwaitProcessDeath", killed=True, offline=True),
    Phase("verify-removed", "verifyRemovalFallsBackToTheOriginalAndAwaitProcessDeath", killed=True, offline=True),
    Phase(
        "verify-missing",
        "verifyADeletedLanguageFileFallsBackAndIsListedAsMissing",
        killed=False,
        offline=True,
        delete_first=SELECTED_LANGUAGE_FILE,
    ),
)


class PhaseFailed(Exception):
    pass


def shell(command: str) -> subprocess.CompletedProcess[str]:
    return adb("shell", command, timeout=120)


def app_pids() -> list[int]:
    return [int(pid) for pid in shell(f"pidof {APP_PACKAGE}").stdout.split()]


def force_stop() -> None:
    """Force-stops the app and proves that its process is gone."""
    stopped = shell(f"am force-stop {APP_PACKAGE}")
    if stopped.returncode != 0:
        raise PhaseFailed(f"force-stop failed: {stopped.stderr.strip()}")
    deadline = time.monotonic() + 15
    while app_pids():
        if time.monotonic() > deadline:
            raise PhaseFailed(f"the app is still running after force-stop: {app_pids()}")
        time.sleep(POLL_SECONDS)


def set_offline(offline: bool) -> None:
    # Each command is allowed to fail; an offline phase itself asserts that no network is left.
    state = "disable" if offline else "enable"
    shell(f"svc wifi {state}")
    shell(f"svc data {state}")
    shell(f"cmd connectivity airplane-mode {'enable' if offline else 'disable'}")
    time.sleep(NETWORK_SETTLE_SECONDS)


def recorded() -> list[tuple[str, int]]:
    """The phases that proved themselves so far, with their process ids."""
    result = shell(f"run-as {APP_PACKAGE} cat {STATE_FILE}")
    if result.returncode != 0:
        return []
    lines = (line.split() for line in result.stdout.splitlines())
    return [(fields[0], int(fields[1])) for fields in lines if len(fields) == 2 and fields[1].isdigit()]


def recorded_pid(phase: str) -> int | None:
    entries = recorded()
    return entries[-1][1] if entries and entries[-1][0] == phase else None


def delete_app_file(path: str) -> None:
    if shell(f"run-as {APP_PACKAGE} ls {path}").returncode != 0:
        raise PhaseFailed(f"nothing to delete at {path}")
    shell(f"run-as {APP_PACKAGE} rm {path}")
    if shell(f"run-as {APP_PACKAGE} ls {path}").returncode == 0:
        raise PhaseFailed(f"could not delete {path}")


def instrument_command(phase: Phase) -> str:
    return (
        f"am instrument -r -w -e rmdAudioPhase {phase.name} "
        f"-e rmdNetworkDisabled {str(phase.offline).lower()} "
        f"-e class {TEST_CLASS}#{phase.method} {RUNNER}"
    )


def require_passed(phase: Phase, run: RunResult) -> None:
    """A finished phase ran exactly its own test, which passed and was not skipped."""
    if not run.completed:
        raise PhaseFailed(f"instrumentation did not complete: {run.problem}")
    if [test.name for test in run.tests] != [phase.method]:
        raise PhaseFailed(f"expected to run {phase.method}, ran {[test.name for test in run.tests]}")
    if run.tests[0].status != OK:
        raise PhaseFailed(f"test status {run.tests[0].status} (skipped or failed)\n{run.tests[0].stack}")


def run_to_completion(phase: Phase) -> int:
    finished = adb("shell", instrument_command(phase), timeout=PHASE_TIMEOUT_SECONDS)
    (REPORTS / f"{phase.name}.log").write_text(finished.stdout + finished.stderr)
    require_passed(phase, parse_instrumentation(finished.stdout))
    pid = recorded_pid(phase.name)
    if pid is None:
        raise PhaseFailed("the test passed without recording its phase")
    force_stop()
    return pid


def run_and_kill(phase: Phase) -> int:
    """Waits for the running test to say it is ready, then force-stops the app under it."""
    log = REPORTS / f"{phase.name}.log"
    with log.open("w") as out:
        process = subprocess.Popen(
            [os.environ.get("ADB", "adb"), "shell", instrument_command(phase)], stdout=out, stderr=subprocess.STDOUT
        )
        try:
            deadline = time.monotonic() + PHASE_TIMEOUT_SECONDS
            while (pid := recorded_pid(phase.name)) is None:
                if process.poll() is not None:
                    raise PhaseFailed("instrumentation ended before the phase was ready (skipped or failed)")
                if time.monotonic() > deadline:
                    raise PhaseFailed("the phase was not ready in time")
                time.sleep(POLL_SECONDS)
            running = app_pids()
            if running != [pid]:
                raise PhaseFailed(f"the test ran in process {pid} but the app's processes are {running}")
            force_stop()
            process.wait(timeout=60)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
    run = parse_instrumentation(log.read_text())
    # The kill must be what ended it: a test that had already finished was not killed while live.
    if run.completed or [(test.name, bool(test.stack.startswith("Test did not finish"))) for test in run.tests] != [
        (phase.method, True)
    ]:
        raise PhaseFailed("the test was not still running when the app was force-stopped")
    return pid


def run_phases() -> int:
    pids: list[int] = []
    for phase in PHASES:
        try:
            set_offline(phase.offline)
            force_stop()
            if phase.delete_first:
                delete_app_file(phase.delete_first)
                print(f"AUDIO_PROCESS_DEATH_DELETED {phase.delete_first}")
            pid = run_and_kill(phase) if phase.killed else run_to_completion(phase)
            if pid in pids:
                raise PhaseFailed(f"process {pid} already ran an earlier phase")
        except (PhaseFailed, subprocess.TimeoutExpired) as failure:
            log = REPORTS / f"{phase.name}.log"
            if log.is_file():
                print(log.read_text()[-6000:])
            print(f"AUDIO_PROCESS_DEATH_FAILED phase={phase.name}: {failure}")
            return 1
        pids.append(pid)
        how = "force-stopped while running" if phase.killed else "finished, then force-stopped"
        print(f"AUDIO_PROCESS_DEATH_PASSED phase={phase.name} pid={pid} ({how}; process gone)", flush=True)
    print(f"AUDIO_PROCESS_DEATH_OK phases={len(PHASES)} pids={','.join(map(str, pids))}")
    return 0


def main() -> int:
    if not os.environ.get("ANDROID_SERIAL"):
        print("AUDIO_PROCESS_DEATH_REFUSED set ANDROID_SERIAL to an emulator")
        return 1
    # No override here: the run also changes the device's network settings.
    if not is_emulator(shell(PROPERTIES).stdout):
        print("AUDIO_PROCESS_DEATH_REFUSED not an emulator; this run uninstalls the app and its data")
        return 1
    for apk in (APP_APK, TEST_APK):
        if not apk.is_file():
            print(f"Missing APK {apk}; build assembleDebug assembleDebugAndroidTest first")
            return 1
    REPORTS.mkdir(parents=True, exist_ok=True)
    for old in REPORTS.glob("*.log"):
        old.unlink()

    uninstall_both()
    try:
        for apk, extra in ((APP_APK, []), (TEST_APK, ["-g"])):
            installed = adb("install", "-t", *extra, "--user", "0", str(apk), timeout=600)
            if installed.returncode != 0 or "Success" not in installed.stdout:
                print(f"Failed to install APK {apk}: {(installed.stdout + installed.stderr).strip()}")
                return 1
        return run_phases()
    finally:
        set_offline(False)
        uninstall_both()


if __name__ == "__main__":
    sys.exit(main())
