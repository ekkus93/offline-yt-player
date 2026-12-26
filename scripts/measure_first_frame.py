#!/usr/bin/env python3
"""Measure the first rendered frame of a release build over N cold starts.

Two metrics, both in milliseconds:

player  (the one the earlier "Player first frame" figures are about) The Library's Continue
        button is tapped in a fresh process. The number is the longest UI frame after the tap,
        FrameCompleted minus IntendedVsync from `dumpsys gfxinfo <package> framestats`: the frame
        that first draws the Player screen. It is not the first decoded video frame.
launch  `am start -W` TotalTime of a COLD launch: from the launch request to the first frame of
        MainActivity, which may still be loading the Library. WaitTime is recorded too. The app
        does not call reportFullyDrawn, so there is no fully-drawn number.

"first" samples are the first run after an install; "fresh" samples are later cold processes of
one install, after one discarded warm-up run. The package must be a .bench one
(scripts/bench_application_id.gradle): it is uninstalled before and after, so a personal app is
never touched. With --seed-apk (a debug build signed with the same key) a video is put into the
Library before the release build is installed over it; the player metric needs this.
No system setting is changed. The screen must be on and unlocked.
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import os
import re
import statistics
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from seed_fixture_library import seed  # noqa: E402

ACTIVITY = "com.ekkus.offlineytplayer.MainActivity"


def parse_am_start(output: str) -> dict[str, object]:
    """Read `am start -W`. Only a successful cold start is a sample."""
    fields = dict(re.findall(r"^(\w+): (\S+)", output, re.MULTILINE))
    if fields.get("Status") != "ok" or fields.get("LaunchState") != "COLD" or "TotalTime" not in fields:
        raise ValueError(f"not a cold start: {output.strip()}")
    return {"total_ms": int(fields["TotalTime"]), "wait_ms": int(fields["WaitTime"])}


def frame_durations(output: str) -> list[float]:
    """Milliseconds of each frame in `dumpsys gfxinfo <package> framestats`."""
    durations: list[float] = []
    header: list[str] | None = None
    inside = False
    for line in output.splitlines():
        line = line.strip()
        if line == "---PROFILEDATA---":
            inside = not inside
            header = None
        elif inside and line:
            cells = line.rstrip(",").split(",")
            if header is None:
                header = cells
                continue
            row = dict(zip(header, cells))
            start, end = int(row["IntendedVsync"]), int(row["FrameCompleted"])
            if 0 < start < end:
                durations.append((end - start) / 1e6)
    return durations


def summarize(values: list[float]) -> dict[str, float]:
    quartiles = statistics.quantiles(values, n=4, method="inclusive") if len(values) > 1 else [values[0]] * 3
    return {
        "count": len(values),
        "median": statistics.median(values),
        "min": min(values),
        "max": max(values),
        "q1": quartiles[0],
        "q3": quartiles[2],
        "iqr": quartiles[2] - quartiles[0],
    }


def find_center(dump: str, label: str) -> tuple[int, int] | None:
    """Center of the first node whose text or description is, or starts with, the label."""
    start = dump.find("<?xml")
    end = dump.rfind("</hierarchy>")
    if start < 0 or end < 0:
        return None
    nodes = list(ET.fromstring(dump[start : end + len("</hierarchy>")]).iter("node"))
    for matches in (lambda value: value == label, lambda value: value.startswith(label)):
        for node in nodes:
            if matches(node.get("text", "")) or matches(node.get("content-desc", "")):
                left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
                return (left + right) // 2, (top + bottom) // 2
    return None


class Device:
    def __init__(self, serial: str, package: str) -> None:
        self.serial = serial
        self.package = package

    def adb(self, *args: str, check: bool = True, timeout: float = 600) -> str:
        result = subprocess.run(
            [os.environ.get("ADB", "adb"), "-s", self.serial, *args],
            capture_output=True, text=True, timeout=timeout, check=False,
        )
        if check and result.returncode != 0:
            raise SystemExit(f"adb {' '.join(args)} failed: {(result.stdout + result.stderr).strip()}")
        return result.stdout

    def shell(self, command: str, check: bool = True) -> str:
        return self.adb("shell", command, check=check)

    def install(self, apk: Path) -> None:
        # -g: a first launch must not stop on the notification permission dialog.
        output = self.adb("install", "--user", "0", "-t", "-g", str(apk))
        if "Success" not in output:
            raise SystemExit(f"Failed to install APK {apk}: {output.strip()}")

    def uninstall(self) -> None:
        self.adb("uninstall", self.package, check=False)

    def stop(self) -> None:
        self.shell(f"am force-stop {self.package}")

    def start(self) -> dict[str, object]:
        return parse_am_start(self.shell(f"am start -W -n {self.package}/{ACTIVITY}"))

    def dump_ui(self) -> str:
        return self.adb("exec-out", "uiautomator dump /dev/tty", check=False)

    def wait_for(self, label: str, attempts: int = 10) -> tuple[int, int]:
        for _ in range(attempts):
            center = find_center(self.dump_ui(), label)
            if center:
                return center
            time.sleep(1)
        raise SystemExit(f"'{label}' is not on the screen of {self.package}")


def install_for_sample(device: Device, args: argparse.Namespace) -> None:
    """A new install. With --seed-apk, the release build goes on top of a seeded debug one."""
    device.uninstall()
    if args.seed_apk:
        device.install(args.seed_apk)
        device.start()
        time.sleep(args.load)
        seed(device.serial, device.package, 1)
    device.install(args.apk)


def sample(device: Device, args: argparse.Namespace, place: dict[str, tuple[int, int]]) -> dict[str, object]:
    device.stop()
    time.sleep(args.pause)
    launch = device.start()
    if args.metric == "launch":
        return {**launch, "value_ms": float(launch["total_ms"])}
    time.sleep(args.load)
    # The layout is the same in every process: locate the button once, then tap blind, so that no
    # accessibility dump runs between the launch and the measured tap.
    if "tap" not in place:
        place["tap"] = device.wait_for(args.tap)
        device.stop()
        time.sleep(args.pause)
        launch = device.start()
        time.sleep(args.load)
    device.shell(f"dumpsys gfxinfo {device.package} reset")
    device.shell("input tap %d %d" % place["tap"])
    time.sleep(args.settle)
    frames = frame_durations(device.shell(f"dumpsys gfxinfo {device.package} framestats"))
    device.wait_for(args.expect)
    if not frames:
        raise SystemExit("no frames were recorded after the tap")
    # The ring holds 120 frames per window; a full one may have dropped the Player's first.
    if len(frames) >= 120:
        raise SystemExit("frame history is full; use a shorter --settle")
    return {**launch, "value_ms": max(frames), "frames": len(frames)}


def device_record(device: Device) -> dict[str, str]:
    def first(command: str, pattern: str) -> str:
        found = re.search(pattern, device.shell(command, check=False))
        return found.group(1).strip() if found else "unknown"

    def value(command: str) -> str:
        return device.shell(command, check=False).strip() or "unknown"

    return {
        "serial": device.serial,
        "model": value("getprop ro.product.model"),
        "android": value("getprop ro.build.version.release"),
        "sdk": value("getprop ro.build.version.sdk"),
        "device_build_type": value("getprop ro.build.type"),
        "fingerprint": value("getprop ro.build.fingerprint"),
        "screen_size": value("wm size"),
        "density": value("wm density"),
        "refresh_rate": first("dumpsys display", r"(?:renderFrameRate|refreshRate)[ =]([\d.]+)"),
        "gles": first("dumpsys SurfaceFlinger", r"GLES: (.*)"),
        "hwui_renderer": value("getprop debug.hwui.renderer"),
        "window_animation_scale": value("settings get global window_animation_scale"),
        "animator_duration_scale": value("settings get global animator_duration_scale"),
        "battery": first("dumpsys battery", r"level: (\d+)"),
        "thermal_status": first("dumpsys thermalservice", r"Thermal Status: (\d+)"),
    }


def apk_tool() -> str:
    """$AAPT2, else the one of the newest installed build-tools."""
    if "AAPT2" in os.environ:
        return os.environ["AAPT2"]
    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/Sdk"))
    installed = sorted(
        sdk.glob("build-tools/*/aapt2"), key=lambda p: [int(n) for n in re.findall(r"\d+", p.parent.name)]
    )
    return str(installed[-1]) if installed else "aapt2"


def apk_badging(apk: Path) -> tuple[str, bool]:
    """The APK's package name and whether it is debuggable."""
    output = subprocess.run(
        [apk_tool(), "dump", "badging", str(apk)], capture_output=True, text=True, check=True
    ).stdout
    package = re.search(r"^package: name='([^']+)'", output, re.MULTILINE)
    if not package:
        raise SystemExit(f"cannot read the package name of {apk}")
    return package.group(1), "application-debuggable" in output


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--apk", type=Path, required=True, help="release APK")
    parser.add_argument("--git-sha", required=True, help="revision the APK was built from")
    parser.add_argument("--metric", choices=("launch", "player"), required=True)
    parser.add_argument("--seed-apk", type=Path, help="debug APK of the same package and signing key")
    parser.add_argument("--samples", type=int, default=15, help="fresh-process samples (default 15)")
    parser.add_argument("--first-samples", type=int, default=5, help="first-run-after-install samples (default 5)")
    parser.add_argument("--out", type=Path, required=True, help="JSON file for the raw timings")
    parser.add_argument("--tap", default="Continue", help="what opens the Player")
    parser.add_argument("--expect", default="On this phone", help="text proving the Player opened")
    parser.add_argument("--pause", type=float, default=2.0, help="seconds between force-stop and start")
    parser.add_argument("--load", type=float, default=3.0, help="seconds for the Library to load")
    parser.add_argument("--settle", type=float, default=1.5, help="seconds after the tap")
    args = parser.parse_args(argv)
    if not args.serial:
        parser.error("pass --serial or set ANDROID_SERIAL")
    if args.metric == "player" and not args.seed_apk:
        parser.error("the player metric needs --seed-apk")
    if args.samples < 1 or args.first_samples < 0:
        parser.error("--samples must be at least 1 and --first-samples at least 0")
    for apk in (args.apk, args.seed_apk):
        if apk and not apk.is_file():
            parser.error(f"missing APK {apk}")
    return args


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    package, debuggable = apk_badging(args.apk)
    if not package.endswith(".bench"):
        raise SystemExit(f"{package} is not a .bench package; refusing to install or uninstall it")
    if debuggable:
        raise SystemExit(f"{args.apk} is debuggable; measure a release build")
    if args.seed_apk and apk_badging(args.seed_apk)[0] != package:
        raise SystemExit("--seed-apk is a different package from --apk")

    device = Device(args.serial, package)
    record: dict[str, object] = {
        "started": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
        "metric": args.metric,
        "git_sha": args.git_sha,
        "apk": str(args.apk),
        "apk_sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
        "app_build_type": "release",
        "package": package,
        "seeded_videos": 1 if args.seed_apk else 0,
        "device": device_record(device),
    }
    place: dict[str, tuple[int, int]] = {}
    first: list[dict[str, object]] = []
    fresh: list[dict[str, object]] = []
    try:
        if args.first_samples and args.metric == "player":
            # Find the button on a throwaway install, so every first run is tapped blind.
            install_for_sample(device, args)
            sample(device, args, place)
        for number in range(args.first_samples):
            install_for_sample(device, args)
            first.append(sample(device, args, place))
            print(f"first {number + 1}: {first[-1]['value_ms']:.1f} ms", flush=True)
        install_for_sample(device, args)
        sample(device, args, place)
        for number in range(args.samples):
            fresh.append(sample(device, args, place))
            print(f"fresh {number + 1}: {fresh[-1]['value_ms']:.1f} ms", flush=True)
        record["dexopt"] = [
            line.strip()
            for line in device.shell(f"dumpsys package {package}", check=False).splitlines()
            if "status=" in line
        ]
    finally:
        device.uninstall()

    for name, samples in (("first", first), ("fresh", fresh)):
        record[name] = {"samples": samples}
        if samples:
            values = [float(entry["value_ms"]) for entry in samples]
            record[name]["summary"] = summarize(values)
            print(f"RAW {name} " + " ".join(f"{value:.1f}" for value in values))
            print(f"SUMMARY {name} " + " ".join(f"{k}={v:.1f}" for k, v in record[name]["summary"].items()))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(record, indent=2) + "\n")
    print(f"MEASURED {args.metric} git={args.git_sha} apk_sha256={record['apk_sha256']} out={args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
