#!/usr/bin/env python3
"""Verify expected Android golden PNGs and raster SHA sidecars.

The raster SHA-256 is over bitmap dimensions and pixels, not PNG file bytes.
This validator checks export completeness; Android instrumentation checks hashes.
"""
import argparse
import re
import sys
from pathlib import Path

NAMES = (
    "library_empty", "library_populated", "add_invalid", "add_resolved",
    "download_setup", "downloads_active", "downloads_failure", "player",
    "settings_hub", "smallest_portrait", "large_font_library", "large_font_settings",
    "library_populated_dark", "add_resolved_dark", "downloads_active_dark",
    "downloads_failure_dark", "player_dark", "settings_hub_dark",
    "player_fullscreen", "player_fullscreen_hidden",
    "add_audio_summary", "add_audio_languages_short", "add_audio_languages_long",
    "player_audio_languages",
)
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def read_png_signature(path: Path) -> bool:
    with path.open("rb") as stream:
        return stream.read(len(PNG_SIGNATURE)) == PNG_SIGNATURE


def verify(directory: Path) -> int:
    failures = []
    manifest = []
    digest_owners: dict[str, str] = {}
    for name in NAMES:
        png = directory / f"{name}.png"
        # MediaStore may append the MIME-derived .txt extension to a supplied
        # .sha256 DISPLAY_NAME. Accept that exported spelling as well as the
        # app-private direct-copy spelling.
        sidecar = directory / f"{name}.sha256"
        if not sidecar.is_file():
            sidecar = directory / f"{name}.sha256.txt"
        if not png.is_file() or not read_png_signature(png):
            failures.append(f"{name}: missing or invalid PNG")
        if not sidecar.is_file():
            failures.append(f"{name}: missing raster SHA-256 sidecar")
            continue
        digest_line = sidecar.read_text(encoding="utf-8").strip()
        if not re.fullmatch(rf"{re.escape(name)}=[0-9a-f]{{64}}", digest_line):
            failures.append(f"{name}: malformed raster SHA-256 sidecar")
        else:
            manifest.append(digest_line)
            # Two cases with one raster means a case captured the wrong screen.
            owner = digest_owners.setdefault(digest_line.split("=", 1)[1], name)
            if owner != name:
                failures.append(f"{name}: same raster SHA-256 as {owner}")
    if failures:
        for failure in failures:
            print(f"ANDROID_GOLDEN_EVIDENCE_MISSING: {failure}", file=sys.stderr)
        return 1
    (directory / "golden-raster-sha256.txt").write_text(
        "\n".join(manifest) + "\n", encoding="utf-8"
    )
    print(f"ANDROID_GOLDEN_EVIDENCE_OK: {len(NAMES)} PNG/raster-digest pairs")
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    sys.exit(verify(parser.parse_args().directory))
