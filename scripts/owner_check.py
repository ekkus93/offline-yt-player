#!/usr/bin/env python3
"""Show the Recovery screen and Add's refusals on a phone without touching the real app.

Everything here acts on a second app, "TEST COPY" (application id ending ".ownercheck"),
which Android keeps apart from the real app: its own files, settings and permissions. No
command installs over, clears or uninstalls the real app.

    python3 scripts/owner_check.py build
    export ANDROID_SERIAL=<serial from `adb devices`>
    python3 scripts/owner_check.py install
    python3 scripts/owner_check.py damaged unreadable|malformed|newer
    python3 scripts/owner_check.py healthy
    python3 scripts/owner_check.py refused unavailable|offline-live|sign-in
    python3 scripts/owner_check.py remove

`build` needs ANDROID_HOME and the NDK that CI uses. Its Rust libraries are built with the
test-only `fixture-sources` feature into cargo's own directory, target/owner-check/cargo, so
that no ordinary build can package them by accident. The libraries under target/<abi>/debug are
left as they are. The directory is kept to make the next `build` quicker.
"""

from __future__ import annotations

import argparse
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
REAL_PACKAGE = "com.ekkus.offlineytplayer"
PACKAGE = f"{REAL_PACKAGE}.ownercheck"
ACTIVITY = f"{PACKAGE}/{REAL_PACKAGE}.MainActivity"
DATABASE = "files/offline-yt-player.sqlite3"
NDK_VERSION = "30.0.16248370"
TARGETS = ("aarch64-linux-android", "x86_64-linux-android")
FIXTURE_MARKER = b"oyp-fixture-dubbed-source"
# Only the test copy's Gradle build is told to read libraries from here.
RUST_DIR = "target/owner-check/cargo"
BUILT_APK = REPO / "app/build/outputs/apk/ownerCheck/app-ownerCheck.apk"
KEPT_APK = REPO / "tmp/owner-check/owner-check.apk"
DAMAGE = ("unreadable", "malformed", "newer")
REFUSALS = ("unavailable", "offline-live", "sign-in")


class Refused(Exception):
    """A step that was not safe or not possible; nothing further is done."""


def run(command: list[str], **options) -> subprocess.CompletedProcess:
    return subprocess.run(command, check=True, **options)


def android_home() -> Path:
    value = os.environ.get("ANDROID_HOME")
    if not value:
        raise Refused("Set ANDROID_HOME to the Android SDK")
    return Path(value)


def adb(*arguments: str, **options) -> subprocess.CompletedProcess:
    serial = os.environ.get("ANDROID_SERIAL")
    if not serial:
        raise Refused("Set ANDROID_SERIAL to the phone's serial (see `adb devices`)")
    program = shutil.which("adb") or str(android_home() / "platform-tools/adb")
    return run([program, "-s", serial, *arguments], **options)


def ndk_environment() -> dict[str, str]:
    """The linker and compiler settings CI uses for the Android libraries."""
    tools = android_home() / "ndk" / NDK_VERSION / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    if not tools.is_dir():
        raise Refused(f"Android NDK {NDK_VERSION} is not installed under ANDROID_HOME")
    environment = dict(os.environ)
    for target in TARGETS:
        compiler = str(tools / f"{target}26-clang")
        name = target.replace("-", "_")
        environment[f"CARGO_TARGET_{name.upper()}_LINKER"] = compiler
        environment[f"CC_{name}"] = compiler
        environment[f"AR_{name}"] = str(tools / "llvm-ar")
    return environment


def build() -> None:
    environment = ndk_environment()
    BUILT_APK.unlink(missing_ok=True)
    KEPT_APK.unlink(missing_ok=True)
    for target in TARGETS:
        run(
            ["cargo", "build", "-p", "offline-yt-core", "--features", "fixture-sources",
             "--target", target, "--target-dir", RUST_DIR],
            cwd=REPO, env=environment,
        )
    run(
        ["./gradlew", "--no-daemon", "-PoypOwnerCheck", f"-PoypOwnerCheckRustDir={RUST_DIR}",
         ":app:assembleOwnerCheck"],
        cwd=REPO, env=environment,
    )
    KEPT_APK.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(BUILT_APK, KEPT_APK)
    print(f"Built {KEPT_APK}")


def package_of(apk: Path) -> str:
    tools = sorted((android_home() / "build-tools").glob("*/aapt2"))
    if not tools:
        raise Refused("aapt2 was not found under ANDROID_HOME/build-tools")
    return run(
        [str(tools[-1]), "dump", "packagename", str(apk)], capture_output=True, text=True
    ).stdout.strip()


def has_fixture_source(apk: Path) -> bool:
    with zipfile.ZipFile(apk) as archive:
        libraries = [n for n in archive.namelist() if n.endswith("/liboffline_yt_core.so")]
        return bool(libraries) and all(FIXTURE_MARKER in archive.read(n) for n in libraries)


def install(apk: Path = KEPT_APK) -> None:
    if not apk.is_file():
        raise Refused(f"{apk} does not exist; run `build` first")
    package = package_of(apk)
    if package != PACKAGE:
        raise Refused(f"{apk} is {package}, not the test copy; it was not installed")
    if not has_fixture_source(apk):
        raise Refused(f"{apk} lacks the test-only source; run `build` again")
    adb("install", "-r", str(apk))


def launch() -> None:
    adb("shell", "am", "start", "-n", ACTIVITY)


def write_damaged_database(path: Path, kind: str) -> None:
    """A database file the app cannot use, one for each way the core can say why."""
    if kind == "unreadable":
        path.write_bytes(b"This is not a database. It is a test file.\n" * 100)
        return
    connection = sqlite3.connect(path)
    with connection:
        connection.execute(
            "CREATE TABLE schema_meta (id INTEGER PRIMARY KEY, version INTEGER NOT NULL)"
        )
        connection.execute("INSERT INTO schema_meta VALUES (1, ?)", (999 if kind == "newer" else 0,))
    connection.close()
    if kind == "malformed":
        # A sound file header over a first page that is not one.
        content = path.read_bytes()
        path.write_bytes(content[:100] + b"\xff" * (len(content) - 100))


def in_test_copy(script: str, **options) -> None:
    """Run a shell line with the test copy's own identity, which can see only its files."""
    adb("shell", "run-as", PACKAGE, "sh", "-c", f"'{script}'", **options)


def remove_database() -> None:
    adb("shell", "am", "force-stop", PACKAGE)
    in_test_copy(f"mkdir -p files && rm -f {DATABASE} {DATABASE}-wal {DATABASE}-shm")


def damaged(kind: str) -> None:
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "damaged.sqlite3"
        write_damaged_database(path, kind)
        remove_database()
        in_test_copy(f"cat > {DATABASE}", input=path.read_bytes())
    launch()


def healthy() -> None:
    remove_database()
    launch()


def refused(kind: str) -> None:
    link = f"http://127.0.0.1/{kind}.oyp-refused.mp4"
    adb(
        "shell", "am", "start", "-a", "android.intent.action.SEND", "-t", "text/plain",
        "--es", "android.intent.extra.TEXT", link, "-n", ACTIVITY,
    )


def remove() -> None:
    adb("uninstall", PACKAGE)


def main(arguments: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("build")
    commands.add_parser("install")
    commands.add_parser("damaged").add_argument("kind", choices=DAMAGE)
    commands.add_parser("healthy")
    commands.add_parser("refused").add_argument("kind", choices=REFUSALS)
    commands.add_parser("remove")
    options = parser.parse_args(arguments)
    actions = {"build": build, "install": install, "healthy": healthy, "remove": remove}
    try:
        if options.command == "damaged":
            damaged(options.kind)
        elif options.command == "refused":
            refused(options.kind)
        else:
            actions[options.command]()
    except Refused as problem:
        print(f"OWNER_CHECK_REFUSED {problem}", file=sys.stderr)
        return 1
    except subprocess.CalledProcessError as failure:
        print(f"OWNER_CHECK_FAILED {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
