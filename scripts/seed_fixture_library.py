#!/usr/bin/env python3
"""Put playable videos into an installed debug build's Library, from packaged test media.

For measurements and hand checks on an isolated copy of the app (see
scripts/bench_application_id.gradle). The app must be debuggable (run-as) and must have been
launched once, so that its database exists. The videos stay when a release build signed with the
same key is installed over it.
"""

from __future__ import annotations

import argparse
import os
import sqlite3
import subprocess
import sys
import tempfile
from pathlib import Path

BENCH_PACKAGE = "com.ekkus.offlineytplayer.bench"
DATABASE = "files/offline-yt-player.sqlite3"
FIXTURES = Path(__file__).resolve().parents[1] / "app/src/androidTest/assets/playback"
MEDIA = (
    ("video", '"Video"', "video.mp4", "lang_video_16x9_20s.mp4", "video/mp4"),
    ("audio", '"Audio"', "audio.m4a", "lang_original_44k_20s.m4a", "audio/mp4"),
)


def item_title(number: int) -> str:
    return f"Video number {number}"


def add_items(database: Path, count: int) -> None:
    """Insert the rows for [count] videos, the first of them half watched."""
    connection = sqlite3.connect(database)
    with connection:
        for number in range(1, count + 1):
            item = f"bench-{number}"
            connection.execute(
                "INSERT OR REPLACE INTO library_items(item_id, provider, source_media_id, canonical_url, "
                "display_title, duration_ms, quality_label, created_at_epoch_ms, playback_position_ms, completed) "
                "VALUES(?, 'fixture', ?, ?, ?, 20000, '720p', ?, ?, 0)",
                (item, item, f"https://fixture.invalid/watch/{item}", item_title(number),
                 1_700_000_000_000 - number, 5000 if number == 1 else 0),
            )
            for asset, kind, name, fixture, mime in MEDIA:
                connection.execute(
                    "INSERT OR REPLACE INTO assets(item_id, asset_id, kind_json, relative_path, bytes, sha256, mime_type) "
                    "VALUES(?, ?, ?, ?, ?, NULL, ?)",
                    (item, asset, kind, f"items/{item}/{name}", (FIXTURES / fixture).stat().st_size, mime),
                )
    connection.close()


def seed(serial: str, package: str, count: int) -> None:
    adb = [os.environ.get("ADB", "adb"), "-s", serial]

    def run(command: str, data: bytes | None = None) -> bytes:
        # exec-in and exec-out carry bytes unchanged.
        direction = "exec-in" if data is not None else "exec-out"
        result = subprocess.run([*adb, direction, command], input=data, capture_output=True, timeout=120, check=True)
        return result.stdout

    run(f"am force-stop {package}")
    with tempfile.TemporaryDirectory() as tmp:
        database = Path(tmp) / "library.sqlite3"
        database.write_bytes(run(f"run-as {package} cat {DATABASE}"))
        if not database.read_bytes().startswith(b"SQLite format 3"):
            raise SystemExit(f"{package} has no Library database yet; launch it once first")
        add_items(database, count)
        for number in range(1, count + 1):
            folder = f"files/items/bench-{number}"
            run(f"run-as {package} mkdir -p {folder}")
            for _, _, name, fixture, _ in MEDIA:
                run(f"run-as {package} sh -c 'cat > {folder}/{name}'", (FIXTURES / fixture).read_bytes())
        run(f"run-as {package} sh -c 'cat > {DATABASE}'", database.read_bytes())


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--package", default=BENCH_PACKAGE)
    parser.add_argument("--items", type=int, default=1)
    args = parser.parse_args(argv)
    if not args.serial:
        parser.error("pass --serial or set ANDROID_SERIAL")
    if not args.package.endswith(".bench"):
        parser.error("only a .bench package is seeded; a personal Library is never written to")
    seed(args.serial, args.package, args.items)
    print(f"SEEDED package={args.package} items={args.items}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
