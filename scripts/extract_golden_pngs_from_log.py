#!/usr/bin/env python3
"""Rebuild golden PNGs printed by print_changed_golden_pngs.py from a saved CI job log.

Usage: extract_golden_pngs_from_log.py <job-log> <output-dir>

Anything before a marker (GitHub's timestamp, `gh run view` columns) is ignored. Each
case is checked against the manifest: chunk numbering, byte length, PNG file SHA-256
and the ARGB raster SHA-256 the device logged. Complete cases are written even when
others fail. Only the fixed golden fixture names are ever written.

Exit status: 0 every printed case was rebuilt, 1 something is incomplete, 2 bad usage.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import re
import struct
import sys
import zlib
from pathlib import Path

from verify_android_golden_exports import NAMES, PNG_SIGNATURE

MANIFEST_BEGIN = re.compile(r"GOLDEN_PNG_MANIFEST_BEGIN version=2 cases=(\d+) chunk_chars=(\d+) ")
MANIFEST_CASE = re.compile(r"GOLDEN_PNG_CASE (index=\d+ name=\S+ status=[a-z_]+.*)")
CHUNK = re.compile(r"GOLDEN_PNG_CHUNK name=(\S+) index=(\d+) total=(\d+) data=(\S*)")
EMITTED_FIELDS = ("bytes", "chunks", "png_sha256", "raster_sha256")
MAX_PIXELS = 4096 * 4096


def raster_sha256(png: bytes) -> str:
    """Digest of width, height and unpremultiplied ARGB pixels, as the golden test computes it.

    Reads what Android's PNG encoder writes: 8-bit RGB or RGBA, not interlaced.
    """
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

    digest = hashlib.sha256(struct.pack(">II", width, height))
    previous = bytearray(stride)
    argb = bytearray(b"\xff") * (width * 4)
    for y in range(height):
        start = y * (stride + 1)
        kind = raw[start]
        row = bytearray(raw[start + 1 : start + 1 + stride])
        if kind == 1:
            for i in range(channels, stride):
                row[i] = (row[i] + row[i - channels]) & 255
        elif kind == 2:
            row = bytearray((a + b) & 255 for a, b in zip(row, previous))
        elif kind == 3:
            for i in range(stride):
                left = row[i - channels] if i >= channels else 0
                row[i] = (row[i] + (left + previous[i]) // 2) & 255
        elif kind == 4:
            for i in range(stride):
                a = row[i - channels] if i >= channels else 0
                b = previous[i]
                c = previous[i - channels] if i >= channels else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                row[i] = (row[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        elif kind != 0:
            raise ValueError("unknown PNG filter")
        previous = row
        argb[1::4], argb[2::4], argb[3::4] = row[0::channels], row[1::channels], row[2::channels]
        if channels == 4:
            argb[0::4] = row[3::4]
        digest.update(argb)
    return digest.hexdigest()


def rebuild(case: dict, chunks: list[tuple[int, int, str]], chunk_chars: int) -> tuple[bytes | None, list[str]]:
    """Return the verified PNG, or None and what is wrong with this case."""
    if case["status"] != "emitted":
        return None, [f"not printed by CI ({case['status']})"]
    try:
        size, total = int(case["bytes"]), int(case["chunks"])
        png_digest, raster = case["png_sha256"], case["raster_sha256"]
    except (KeyError, ValueError):
        return None, ["corrupt manifest entry"]
    problems: list[str] = []
    parts: dict[int, str] = {}
    for number, stated_total, data in chunks:
        if stated_total != total or not 1 <= number <= total:
            problems.append(f"corrupt chunk numbering ({number}/{stated_total}, manifest has {total})")
        elif number in parts:
            problems.append(f"repeated chunk {number}")
        else:
            parts[number] = data
            if (number < total and len(data) != chunk_chars) or len(data) > chunk_chars:
                problems.append(f"truncated or padded chunk {number}")
    missing = [number for number in range(1, total + 1) if number not in parts]
    if missing:
        shown = ",".join(map(str, missing[:10])) + ("..." if len(missing) > 10 else "")
        problems.append(f"missing {len(missing)} of {total} chunks ({shown})")
    if problems:
        return None, problems
    try:
        data = base64.b64decode("".join(parts[n] for n in range(1, total + 1)), validate=True)
    except (binascii.Error, ValueError):
        return None, ["corrupt base64 data"]
    if len(data) != size:
        return None, [f"truncated or corrupt: {len(data)} bytes, manifest has {size}"]
    if hashlib.sha256(data).hexdigest() != png_digest:
        return None, ["corrupt: PNG file digest mismatch"]
    try:
        actual = raster_sha256(data)
    except (ValueError, zlib.error, struct.error) as error:
        return None, [f"corrupt PNG: {error}"]
    if actual != raster:
        return None, [f"raster digest mismatch: decoded {actual}, device logged {raster}"]
    return data, []


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("usage: extract_golden_pngs_from_log.py <job-log> <output-dir>", file=sys.stderr)
        return 2
    out = Path(argv[2])
    headers: list[tuple[int, int]] = []
    cases: list[dict] = []
    chunks: dict[str, list[tuple[int, int, str]]] = {}
    none_changed = False
    errors: list[str] = []
    for line in Path(argv[1]).read_text(encoding="utf-8", errors="replace").splitlines():
        if match := CHUNK.search(line):
            chunks.setdefault(match[1], []).append((int(match[2]), int(match[3]), match[4]))
        elif match := MANIFEST_BEGIN.search(line):
            headers.append((int(match[1]), int(match[2])))
        elif match := MANIFEST_CASE.search(line):
            cases.append(dict(field.split("=", 1) for field in match[1].split() if "=" in field))
        elif "GOLDEN_PNG_REFUSED " in line:
            errors.append("CI refused to print a changed case that is not a golden fixture")
        elif "GOLDEN_PNG_NONE " in line:
            none_changed = True

    if not headers:
        if none_changed and not chunks and not errors:
            print("no goldens changed")
            return 0
        print("\n".join(errors + ["no golden manifest found in log"]), file=sys.stderr)
        return 1
    if len(headers) > 1:
        print("log holds more than one golden manifest; extract one job at a time", file=sys.stderr)
        return 1
    expected_cases, chunk_chars = headers[0]
    if len(cases) != expected_cases:
        errors.append(f"manifest is truncated or repeated: {len(cases)} of {expected_cases} cases")

    listed: set[str] = set()
    written = 0
    for case in cases:
        name = case["name"]
        if name not in NAMES:
            errors.append("refused a manifest entry that is not a golden fixture")
            continue
        if name in listed:
            errors.append(f"{name}: listed twice in the manifest")
            continue
        listed.add(name)
        if case["status"] == "not_selected":
            print(f"{name}: not selected for this run")
            continue
        data, problems = rebuild(case, chunks.get(name, []), chunk_chars)
        if data is None:
            errors.extend(f"{name}: {problem}" for problem in problems)
            continue
        out.mkdir(parents=True, exist_ok=True)
        (out / f"{name}.png").write_bytes(data)
        print(out / f"{name}.png")
        written += 1
    if unlisted := set(chunks) - listed:
        errors.append(f"refused chunks for {len(unlisted)} name(s) not in the manifest")
    print(f"rebuilt {written} of {expected_cases} changed goldens")
    for error in errors:
        print(error, file=sys.stderr)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
