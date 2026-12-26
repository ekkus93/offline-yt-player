#!/usr/bin/env python3
"""Run one instrumentation class (or CLASS#METHOD) on the connected device without Gradle.

Mirrors what `connectedDebugAndroidTest` does per invocation (AGP 9 test engine, captured
with --info on 2026-12-14): install the app with `adb install -t --user 0`, install the
test APK with `adb install -t -g --user 0`, run `am instrument -r -w -e class ...`, then
uninstall both. Every class therefore still starts from a fresh install in a fresh
instrumentation process, but without Gradle's per-invocation startup and up-to-date
checks, which cost about 18 s per class on a fast CI host and 77 s on a slow one.

Results are written as JUnit XML to the same directory Gradle uses, so
assert_android_smoke_execution.py and summarize_android_test_failures.py work unchanged.
An install failure prints "Failed to install APK" and writes no XML, which the drivers'
opt-in local install retry relies on. The APKs must already be built.

OYP_APPLICATION_ID_SUFFIX names the suffix the APKs were built with (see
scripts/bench_application_id.gradle), so an isolated copy of the app can be tested beside an
installed one. Only the packages with that suffix are then installed and uninstalled.

Uninstalling deletes the app's data, so on a physical device a run under the real application id
is refused before anything changes (scripts/physical_device_guard.py).
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

import physical_device_guard

APP_PACKAGE = "com.ekkus.offlineytplayer"
TEST_PACKAGE = "com.ekkus.offlineytplayer.test"
RUNNER_CLASS = "androidx.test.runner.AndroidJUnitRunner"
RUNNER = f"{TEST_PACKAGE}/{RUNNER_CLASS}"
APP_APK = Path("app/build/outputs/apk/debug/app-debug.apk")
TEST_APK = Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
RESULTS_DIR = Path("app/build/outputs/androidTest-results/connected")

# am instrument status codes (androidx.test InstrumentationResultPrinter).
START, OK, FAILURE, ERROR, IGNORED, ASSUMPTION_FAILURE = 1, 0, -2, -1, -3, -4


@dataclass
class TestResult:
    class_name: str
    name: str
    status: int | None = None
    stack: str = ""


@dataclass
class RunResult:
    tests: list[TestResult] = field(default_factory=list)
    completed: bool = False
    problem: str = ""


def parse_instrumentation(output: str) -> RunResult:
    """Parse `am instrument -r` output. Values may span several lines."""
    run = RunResult()
    status: dict[str, str] = {}
    result: dict[str, str] = {}
    current: TestResult | None = None
    target: dict[str, str] | None = None
    key = ""
    for line in output.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            status[key] = value
            target = status
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(":", 1)[1].strip())
            if code == START:
                current = TestResult(status.get("class", ""), status.get("test", ""))
                run.tests.append(current)
            elif current is not None:
                current.status = code
                current.stack = status.get("stack", "")
                current = None
            status = {}
            target = None
        elif line.startswith("INSTRUMENTATION_RESULT: "):
            key, _, value = line[len("INSTRUMENTATION_RESULT: "):].partition("=")
            result[key] = value
            target = result
        elif line.startswith("INSTRUMENTATION_CODE: "):
            code = int(line.split(":", 1)[1].strip())
            run.completed = code == -1 and "shortMsg" not in result
            if not run.completed:
                run.problem = result.get("shortMsg") or result.get("longMsg") or f"instrumentation code {code}"
            target = None
        elif line.startswith("INSTRUMENTATION_FAILED: "):
            run.problem = line
        elif target is not None and key:
            target[key] += "\n" + line
    if not run.completed and not run.problem:
        run.problem = "instrumentation ended without a result"
    # A test that started but never finished was interrupted (for example a process crash).
    for test in run.tests:
        if test.status is None:
            test.status = ERROR
            test.stack = test.stack or f"Test did not finish: {run.problem}"
    return run


def write_junit_xml(run: RunResult, path: Path, device: str) -> None:
    suite = ET.Element("testsuite", name=device, tests=str(len(run.tests)))
    failures = 0
    skipped = 0
    for test in run.tests:
        case = ET.SubElement(suite, "testcase", classname=test.class_name, name=test.name)
        if test.status in (FAILURE, ERROR):
            failures += 1
            ET.SubElement(case, "failure").text = test.stack
        elif test.status in (IGNORED, ASSUMPTION_FAILURE):
            skipped += 1
            ET.SubElement(case, "skipped")
    if not run.completed:
        failures += 1
        case = ET.SubElement(suite, "testcase", classname="instrumentation", name="run")
        ET.SubElement(case, "failure").text = run.problem
    suite.set("failures", str(failures))
    suite.set("skipped", str(skipped))
    path.parent.mkdir(parents=True, exist_ok=True)
    root = ET.Element("testsuites")
    root.append(suite)
    ET.ElementTree(root).write(path, encoding="unicode", xml_declaration=True)


def adb(*args: str, timeout: float | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [os.environ.get("ADB", "adb"), *args], capture_output=True, text=True, timeout=timeout, check=False
    )


def app_package() -> str:
    return APP_PACKAGE + os.environ.get("OYP_APPLICATION_ID_SUFFIX", "")


def built_package() -> str | None:
    """The application id Gradle recorded beside the app APK, when it did."""
    try:
        return json.loads((APP_APK.parent / "output-metadata.json").read_text())["applicationId"]
    except (OSError, ValueError, KeyError, TypeError):
        return None


def uninstall_both() -> None:
    for package in (app_package(), f"{app_package()}.test"):
        adb("uninstall", package, timeout=120)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--class", dest="test_class", required=True, help="CLASS or CLASS#METHOD")
    parser.add_argument("--timeout", type=float, default=float(os.environ.get("ANDROID_INSTRUMENT_TIMEOUT_SECONDS", "1200")))
    parser.add_argument(
        physical_device_guard.OVERRIDE_FLAG, dest="allow_physical", action="store_true",
        help=physical_device_guard.OVERRIDE_HELP,
    )
    args = parser.parse_args(argv)
    if "," in args.test_class:
        parser.error("run one class per invocation")
    for apk in (APP_APK, TEST_APK):
        if not apk.is_file():
            print(f"Missing APK {apk}; build assembleDebug assembleDebugAndroidTest first")
            return 1

    device = os.environ.get("ANDROID_SERIAL") or "device"
    try:
        # An APK built under another id than the suffix says is installed all the same, so both count.
        os.environ["ANDROID_SERIAL"] = physical_device_guard.check(
            os.environ.get("ANDROID_SERIAL"), {app_package(), built_package() or app_package()}, args.allow_physical
        )
    except physical_device_guard.Refused as refusal:
        print(f"ANDROID_INSTRUMENT_REFUSED {refusal}")
        return 1
    # Remove prior reports before executing so a cached/stale XML cannot pass the gate.
    report = RESULTS_DIR / f"TEST-{device}.xml"
    report.unlink(missing_ok=True)

    uninstall_both()
    try:
        for apk, extra in ((APP_APK, []), (TEST_APK, ["-g"])):
            installed = adb("install", "-t", *extra, "--user", "0", str(apk), timeout=600)
            if installed.returncode != 0 or "Success" not in installed.stdout:
                print(f"Failed to install APK {apk}: {(installed.stdout + installed.stderr).strip()}")
                return 1
        command = (
            f"am instrument -r -w -e class {args.test_class} "
            f"-e additionalTestOutputDir /sdcard/Android/media/{app_package()}/additional_test_output "
            f"{app_package()}.test/{RUNNER_CLASS}"
        )
        transport_note = ""
        try:
            instrumented = adb("shell", command, timeout=args.timeout)
            output = instrumented.stdout
            if instrumented.returncode != 0 or instrumented.stderr.strip():
                transport_note = f"adb shell exit={instrumented.returncode} {instrumented.stderr.strip()}".strip()
        except subprocess.TimeoutExpired as expired:
            output = (expired.stdout or b"").decode() if isinstance(expired.stdout, bytes) else (expired.stdout or "")
            output += f"\nINSTRUMENTATION_FAILED: timed out after {args.timeout:.0f}s\n"
        print(output, end="" if output.endswith("\n") else "\n")
        run = parse_instrumentation(output)
        if not run.completed and transport_note:
            # Output that stops mid-test usually means the adb connection or server went away
            # (another adb client restarting the shared server), not a test failure.
            run.problem = f"{run.problem} ({transport_note})"
        write_junit_xml(run, report, device)
        failed = [t for t in run.tests if t.status in (FAILURE, ERROR)]
        for test in failed:
            print(f"ANDROID_INSTRUMENT_FAILED {test.class_name}#{test.name}")
        if not run.completed:
            print(f"ANDROID_INSTRUMENT_INCOMPLETE {run.problem.splitlines()[0] if run.problem else ''}")
        print(f"ANDROID_INSTRUMENT_DONE class={args.test_class} tests={len(run.tests)} failed={len(failed)}")
        return 0 if run.completed and not failed else 1
    finally:
        uninstall_both()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
