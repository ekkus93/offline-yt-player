#!/usr/bin/env python3
"""Compare golden screenshots pixel by pixel, using only the standard library.

Usage:
  golden_pixel_diff.py diff <expected.png> <actual.png> <diff.png>
  golden_pixel_diff.py rebuild-v1 <job-log> <output-dir>

`diff` prints the changed pixel count, the largest channel difference and both raster digests,
and writes the expected image dimmed with changed pixels in magenta, at twice the size.

`rebuild-v1` recovers the PNGs from the unnumbered GOLDEN_PNG_BEGIN/DATA/END format that CI
printed before December 25, 2026 (run 51782949885 is the one that matters). Newer logs use
extract_golden_pngs_from_log.py. Each PNG must match the length and file SHA-256 on its BEGIN line.

Exit status: 0 done (`diff`: images are equal), 1 images differ or a case could not be rebuilt,
2 bad usage.
"""

from __future__ import annotations

import base64
import hashlib
import re
import struct
import sys
import zlib
from pathlib import Path

from extract_golden_pngs_from_log import raster_sha256
from verify_android_golden_exports import NAMES, PNG_SIGNATURE

BEGIN = re.compile(r"GOLDEN_PNG_BEGIN name=(\S+) bytes=(\d+) file_sha256=([0-9a-f]{64})")
DATA = re.compile(r"GOLDEN_PNG_DATA (\S+)")
END = re.compile(r"GOLDEN_PNG_END name=(\S+)")
MAX_PIXELS = 4096 * 4096
MAGENTA = bytes((255, 0, 255, 255))


def decode(png: bytes) -> tuple[int, int, bytes]:
    """Return width, height and RGBA bytes of an 8-bit, non-interlaced RGB or RGBA PNG."""
    if not png.startswith(PNG_SIGNATURE):
        raise ValueError("not a PNG")
    position, header, compressed = len(PNG_SIGNATURE), None, []
    while position + 8 <= len(png):
        length, kind = struct.unpack(">I4s", png[position : position + 8])
        body = png[position + 8 : position + 8 + length]
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            compressed.append(body)
        position += 12 + length
    if header is None:
        raise ValueError("PNG has no header")
    width, height, depth, colour, _, _, interlace = header
    if depth != 8 or colour not in (2, 6) or interlace or not 0 < width * height <= MAX_PIXELS:
        raise ValueError("unsupported PNG layout")
    channels = 4 if colour == 6 else 3
    stride = width * channels
    expected = height * (stride + 1)
    raw = zlib.decompressobj().decompress(b"".join(compressed), expected + 1)
    if len(raw) != expected:
        raise ValueError("PNG pixel data has the wrong length")

    rgba = bytearray()
    previous = bytearray(stride)
    for y in range(height):
        start = y * (stride + 1)
        kind = raw[start]
        row = bytearray(raw[start + 1 : start + 1 + stride])
        if kind > 4:
            raise ValueError("unknown PNG filter")
        for i in range(stride if kind else 0):
            a = row[i - channels] if i >= channels else 0
            b = previous[i]
            c = previous[i - channels] if i >= channels else 0
            if kind == 1:
                predicted = a
            elif kind == 2:
                predicted = b
            elif kind == 3:
                predicted = (a + b) // 2
            else:
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                predicted = a if pa <= pb and pa <= pc else b if pb <= pc else c
            row[i] = (row[i] + predicted) & 255
        previous = row
        if channels == 4:
            rgba += row
        else:
            for x in range(0, stride, 3):
                rgba += row[x : x + 3] + b"\xff"
    return width, height, bytes(rgba)


def encode(width: int, height: int, rgba: bytes) -> bytes:
    def chunk(kind: bytes, body: bytes) -> bytes:
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    rows = b"".join(b"\x00" + rgba[y * width * 4 : (y + 1) * width * 4] for y in range(height))
    return (
        PNG_SIGNATURE
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(rows, 9))
        + chunk(b"IEND", b"")
    )


def compare(expected: bytes, actual: bytes) -> tuple[list[tuple[int, int]], int, bytes]:
    """Return the changed (x, y) positions, the largest channel difference and the diff PNG."""
    width, height, left = decode(expected)
    other_width, other_height, right = decode(actual)
    if (width, height) != (other_width, other_height):
        raise ValueError(f"sizes differ: {width}x{height} and {other_width}x{other_height}")
    changed: list[tuple[int, int]] = []
    largest = 0
    marked = bytearray()
    for y in range(height):
        row = bytearray()
        for x in range(width):
            i = (y * width + x) * 4
            a, b = left[i : i + 4], right[i : i + 4]
            if a == b:
                pixel = bytes((a[0] * 35 // 100, a[1] * 35 // 100, a[2] * 35 // 100, 255))
            else:
                changed.append((x, y))
                largest = max(largest, *(abs(p - q) for p, q in zip(a, b)))
                pixel = MAGENTA
            row += pixel * 2
        marked += row * 2
    return changed, largest, encode(width * 2, height * 2, bytes(marked))


def rebuild_v1(log: str) -> tuple[dict[str, bytes], list[str]]:
    images: dict[str, bytes] = {}
    errors: list[str] = []
    current: tuple[str, int, str] | None = None
    parts: list[str] = []
    for line in log.splitlines():
        if match := BEGIN.search(line):
            if current:
                errors.append(f"{current[0]}: no end marker")
            current, parts = (match[1], int(match[2]), match[3]), []
        elif current and (match := DATA.search(line)):
            parts.append(match[1])
        elif current and (match := END.search(line)):
            name, size, digest = current
            current = None
            if name not in NAMES or match[1] != name:
                errors.append("refused a block that is not one golden fixture")
                continue
            try:
                data = base64.b64decode("".join(parts), validate=True)
            except ValueError:
                errors.append(f"{name}: corrupt base64 data")
                continue
            if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
                errors.append(f"{name}: length or file SHA-256 differs from the log")
                continue
            images[name] = data
    if current:
        errors.append(f"{current[0]}: no end marker")
    if not images:
        errors.append("no image was rebuilt")
    return images, errors


def main(argv: list[str]) -> int:
    if len(argv) == 5 and argv[1] == "diff":
        expected, actual = Path(argv[2]).read_bytes(), Path(argv[3]).read_bytes()
        changed, largest, marked = compare(expected, actual)
        Path(argv[4]).write_bytes(marked)
        print(f"changed_pixels={len(changed)} max_channel_difference={largest}")
        print(f"expected_raster={raster_sha256(expected)}")
        print(f"actual_raster={raster_sha256(actual)}")
        print("pixels=" + " ".join(f"{x},{y}" for x, y in changed[:100]))
        return 1 if changed else 0
    if len(argv) == 4 and argv[1] == "rebuild-v1":
        images, errors = rebuild_v1(Path(argv[2]).read_text(encoding="utf-8", errors="replace"))
        out = Path(argv[3])
        out.mkdir(parents=True, exist_ok=True)
        for name, data in images.items():
            (out / f"{name}.png").write_bytes(data)
            print(f"{name} file_sha256={hashlib.sha256(data).hexdigest()} raster={raster_sha256(data)}")
        for error in errors:
            print(error, file=sys.stderr)
        return 1 if errors else 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
