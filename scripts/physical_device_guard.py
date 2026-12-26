#!/usr/bin/env python3
"""Refuse to install over, clear or uninstall the real app on a physical device.

Uninstalling the app deletes its private storage, which on the owner's phone is a real video
Library with no backup. Every script that can do that calls this first. A device is an emulator
only if its own properties say so (ro.kernel.qemu or ro.boot.qemu is 1, or ro.hardware is
ranchu or goldfish); anything else, including a failed query, counts as physical. The serial's
name proves nothing. With no serial pinned, more than one attached device is refused, whatever
the package.

A shell script pins the device this prints and then keeps using adb as before:

    ANDROID_SERIAL=$(python3 scripts/physical_device_guard.py --package <application id>)
    export ANDROID_SERIAL

Exit status 0 means go on; anything else means nothing on the device may be changed.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys

REAL_PACKAGE = "com.ekkus.offlineytplayer"
OVERRIDE_FLAG = "--allow-uninstall-on-physical-device"
OVERRIDE_HELP = (
    "really act on the real application id on a physical device; this can delete the app's "
    "Library for good"
)
PROPERTIES = "getprop ro.kernel.qemu; getprop ro.boot.qemu; getprop ro.hardware"


class Refused(Exception):
    """The device must not be changed."""


def _adb(*arguments: str) -> str:
    try:
        result = subprocess.run(
            [os.environ.get("ADB", "adb"), *arguments], capture_output=True, text=True, timeout=60, check=False
        )
    except (OSError, subprocess.TimeoutExpired) as failure:
        raise Refused(f"adb {arguments[-1]} could not run: {failure}") from failure
    if result.returncode != 0:
        raise Refused(f"adb {' '.join(arguments)} failed: {result.stderr.strip()}")
    return result.stdout


def pinned_serial(serial: str | None) -> str:
    """The given serial, else that of the only attached device. adb is never left to pick."""
    if serial:
        return serial
    attached = [line.split("\t")[0] for line in _adb("devices").splitlines() if "\t" in line]
    if len(attached) != 1:
        raise Refused(f"{len(attached)} devices are attached; set ANDROID_SERIAL to the one to use")
    return attached[0]


def is_emulator(properties: str) -> bool:
    """Reads the output of PROPERTIES, one line per property, empty when unset."""
    kernel, boot, hardware = ([line.strip() for line in properties.splitlines()] + ["", "", ""])[:3]
    return "1" in (kernel, boot) or hardware in ("ranchu", "goldfish")


def check(serial: str | None, packages: set[str], allow_physical: bool = False) -> str:
    """Returns the serial to use for every later adb call, or raises Refused."""
    serial = pinned_serial(serial)
    if allow_physical or REAL_PACKAGE not in packages:
        return serial
    if not is_emulator(_adb("-s", serial, "shell", PROPERTIES)):
        raise Refused(
            f"{serial} is not an emulator. This run would uninstall {REAL_PACKAGE} there and "
            "delete its Library. To run on a phone, use scripts/run_a54_acceptance.sh, which "
            "installs a separate .bench app."
        )
    return serial


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"), help="default: ANDROID_SERIAL")
    parser.add_argument("--package", required=True, help="application id the caller installs or uninstalls")
    parser.add_argument(OVERRIDE_FLAG, dest="allow_physical", action="store_true", help=OVERRIDE_HELP)
    args = parser.parse_args(argv)
    try:
        print(check(args.serial, {args.package}, args.allow_physical))
    except Refused as refusal:
        print(f"PHYSICAL_DEVICE_GUARD_REFUSED {refusal}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
