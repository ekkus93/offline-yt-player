#!/usr/bin/env python3
"""Rebuild golden PNGs printed by print_changed_golden_pngs.py from a saved CI job log.

Usage: extract_golden_pngs_from_log.py <job-log> <output-dir>

Anything before a marker (GitHub's timestamp, `gh run view` columns) is ignored. The log is
read line by line within the limits of golden_log_protocol.py. A manifest entry is checked
before any of its chunks are kept, and each case is checked against it: chunk numbering and
width, byte length, PNG file SHA-256 and the ARGB raster SHA-256 the device logged.
Complete cases are written even when others fail. Only the fixed golden fixture names are
ever written, and only inside the output directory. Messages never repeat text from the log.

Exit status: 0 every requested case was rebuilt, 1 something is incomplete or refused,
2 bad usage or an unreadable log.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import os
import re
import struct
import sys
import tempfile
import zlib
from dataclasses import dataclass, field
from pathlib import Path

from golden_log_protocol import (
    CHUNK_CHARS,
    EMITTED,
    MAX_INPUT_BYTES,
    MAX_LINE_BYTES,
    MAX_LOG_BYTES,
    MAX_PIXELS,
    MAX_PNG_BYTES,
    NAMES,
    NOT_SELECTED,
    PNG_SIGNATURE,
    STATUSES,
    VERSION,
    chunk_count,
    encoded_chars,
    line_cost,
)

MARKER = b"GOLDEN_PNG_"
MANIFEST_BEGIN = re.compile(
    r"GOLDEN_PNG_MANIFEST_BEGIN version=([0-9]{1,9}) cases=([0-9]{1,9}) chunk_chars=([0-9]{1,9}) "
    r"log_bytes=([0-9]{1,9}) budget=([0-9]{1,9})$"
)
CHUNK = re.compile(r"GOLDEN_PNG_CHUNK name=(\S+) index=([0-9]{1,9}) total=([0-9]{1,9}) data=(\S*)$")
CHUNK_NAME = re.compile(r"GOLDEN_PNG_CHUNK name=(\S+)")
NUMBER = re.compile(r"[0-9]{1,15}")
DIGEST = re.compile(r"[0-9a-f]{64}")
BASE_FIELDS = ("index", "name", "status")
EMITTED_FIELDS = ("bytes", "chunks", "png_sha256", "raster_sha256")
MAX_PROBLEMS_PER_CASE = 5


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


@dataclass
class Case:
    status: str = ""
    size: int = 0
    total: int = 0
    png_sha256: str = ""
    raster_sha256: str = ""
    parts: dict[int, str] = field(default_factory=dict)
    problems: list[str] = field(default_factory=list)

    def fail(self, problem: str) -> None:
        if problem not in self.problems and len(self.problems) < MAX_PROBLEMS_PER_CASE:
            self.problems.append(problem)


@dataclass
class Manifest:
    """What one log declares and carries. Every collection here has a fixed upper size."""

    headers: int = 0
    declared: int = 0
    budget: int = 0
    used: int = 0
    entries: int = 0
    ended: bool = False
    none_changed: bool = False
    cases: dict[str, Case] = field(default_factory=dict)
    errors: dict[str, None] = field(default_factory=dict)

    def fail(self, problem: str) -> None:
        # Only fixed texts and fixture names reach this, so there are few distinct ones.
        self.errors[problem] = None


def parse_header(manifest: Manifest, text: str) -> None:
    manifest.headers += 1
    if manifest.headers > 1:
        return
    match = MANIFEST_BEGIN.match(text)
    if not match:
        manifest.fail("rejected the manifest header: malformed")
        return
    version, cases, chunk_chars, used, budget = map(int, match.groups())
    if version != VERSION:
        manifest.fail(f"rejected the manifest header: version is not {VERSION}")
    elif not 1 <= cases <= len(NAMES):
        manifest.fail(f"rejected the manifest header: case count is not 1 to {len(NAMES)}")
    elif chunk_chars != CHUNK_CHARS:
        manifest.fail(f"rejected the manifest header: chunk width is not {CHUNK_CHARS}")
    elif not used <= budget <= MAX_LOG_BYTES:
        manifest.fail(f"rejected the manifest header: log bytes or budget over {MAX_LOG_BYTES}")
    else:
        manifest.declared, manifest.budget = cases, budget


def check_entry(name: str, fields: dict[str, str], case: Case) -> str | None:
    """Fill in the case from its manifest entry, or say why the entry is refused."""
    status = fields.get("status")
    required = BASE_FIELDS + (EMITTED_FIELDS if status == EMITTED else ())
    for key in (*BASE_FIELDS, *required):
        if not fields.get(key):
            return f"missing {key}"
    if status not in STATUSES:
        return "unknown status"
    allowed = set(required) | ({"bytes"} if status == "too_large" else set())
    if set(fields) - allowed:
        return "unexpected field"
    if fields["index"] != str(NAMES.index(name) + 1):
        return "index does not belong to this case"
    case.status = status
    if status != EMITTED:
        return None
    for key in ("bytes", "chunks"):
        if not NUMBER.fullmatch(fields[key]) or int(fields[key]) == 0:
            return f"{key} is not a positive number in range"
    for key in ("png_sha256", "raster_sha256"):
        if not DIGEST.fullmatch(fields[key]):
            return f"{key} is not a SHA-256"
    size, total = int(fields["bytes"]), int(fields["chunks"])
    if size > MAX_PNG_BYTES:
        return f"bytes is over the {MAX_PNG_BYTES} limit"
    if total != chunk_count(size):
        return f"inconsistent sizes: {size} bytes need {chunk_count(size)} chunks, not {total}"
    case.size, case.total = size, total
    case.png_sha256, case.raster_sha256 = fields["png_sha256"], fields["raster_sha256"]
    return None


def parse_case(manifest: Manifest, text: str) -> None:
    if manifest.ended or manifest.entries > len(NAMES):
        manifest.fail("refused manifest entries outside the manifest")
        return
    manifest.entries += 1
    fields: dict[str, str] = {}
    malformed = False
    for token in text.split()[1:]:
        key, separator, value = token.partition("=")
        malformed = malformed or not separator or key in fields
        fields.setdefault(key, value)
    name = fields.get("name")
    if name not in NAMES:
        manifest.fail("refused a manifest entry that is not a golden fixture")
        return
    if name in manifest.cases:
        manifest.cases[name].fail("listed twice in the manifest")
        return
    case = manifest.cases[name] = Case()
    problem = "duplicate or stray field" if malformed else check_entry(name, fields, case)
    if problem is None and case.status == EMITTED:
        cost = line_cost(name, case.size)
        if manifest.used + cost > manifest.budget:
            problem = "the declared images exceed the log budget"
        else:
            manifest.used += cost
    if problem is not None:
        case.status = ""
        case.fail(f"rejected manifest entry: {problem}")


def parse_chunk(manifest: Manifest, text: str) -> None:
    named = CHUNK_NAME.match(text)
    name = named[1] if named else None
    if name not in NAMES:
        manifest.fail("refused chunks for a name that is not a golden fixture")
        return
    case = manifest.cases.get(name)
    if case is None:
        manifest.fail(f"{name}: refused chunks for a case the manifest does not list")
        return
    if case.status != EMITTED:
        if case.status:
            case.fail("refused chunks for a case the manifest says was not printed")
        return
    match = CHUNK.match(text)
    if not match:
        case.fail("malformed chunk line")
        return
    number, total, data = int(match[2]), int(match[3]), match[4]
    if total != case.total or not 1 <= number <= case.total:
        case.fail(f"corrupt chunk numbering ({number}/{total}, manifest has {case.total})")
        return
    if number in case.parts:
        case.fail(f"repeated chunk {number}")
        return
    width = CHUNK_CHARS if number < case.total else encoded_chars(case.size) - (case.total - 1) * CHUNK_CHARS
    if len(data) != width:
        kind = "truncated or padded" if number < case.total else "truncated or corrupt"
        case.fail(f"{kind} chunk {number}: {len(data)} characters, expected {width}")
        # Held as empty, so that it counts as seen without keeping bad data.
        data = ""
    case.parts[number] = data


def parse_line(manifest: Manifest, text: str) -> None:
    text = text[text.index("GOLDEN_PNG_") :].rstrip()
    if text.startswith("GOLDEN_PNG_MANIFEST_BEGIN "):
        parse_header(manifest, text)
    elif text.startswith("GOLDEN_PNG_REFUSED "):
        manifest.fail("CI refused to print a changed case that is not a golden fixture")
    elif text.startswith("GOLDEN_PNG_NONE "):
        manifest.none_changed = True
    elif not manifest.declared:
        return
    elif text == "GOLDEN_PNG_MANIFEST_END":
        manifest.ended = True
    elif text.startswith("GOLDEN_PNG_CASE "):
        parse_case(manifest, text)
    elif text.startswith("GOLDEN_PNG_CHUNK "):
        parse_chunk(manifest, text)


def read_log(path: Path) -> Manifest | None:
    """Read the log a bounded line at a time. None when it is larger than the input limit."""
    manifest = Manifest()
    consumed = 0
    with path.open("rb") as stream:
        while line := stream.readline(MAX_LINE_BYTES + 1):
            consumed += len(line)
            if len(line) > MAX_LINE_BYTES:
                if MARKER in line:
                    manifest.fail(f"refused a marker line longer than {MAX_LINE_BYTES} bytes")
                # Skip the rest of the line without keeping it.
                while not line.endswith(b"\n") and consumed <= MAX_INPUT_BYTES:
                    line = stream.readline(MAX_LINE_BYTES)
                    if not line:
                        break
                    consumed += len(line)
            elif MARKER in line:
                parse_line(manifest, line.decode("utf-8", errors="replace"))
            if consumed > MAX_INPUT_BYTES:
                return None
    return manifest


def rebuild(case: Case) -> tuple[bytes | None, list[str]]:
    """Return the verified PNG, or None and what is wrong with this case."""
    problems = list(case.problems)
    if not case.status:
        return None, problems
    if case.status != EMITTED:
        return None, problems + [f"not printed by CI ({case.status})"]
    missing = [number for number in range(1, case.total + 1) if number not in case.parts]
    if missing:
        shown = ",".join(map(str, missing[:10])) + ("..." if len(missing) > 10 else "")
        problems.append(f"missing {len(missing)} of {case.total} chunks ({shown})")
    if problems:
        return None, problems
    try:
        data = base64.b64decode("".join(case.parts[n] for n in range(1, case.total + 1)), validate=True)
    except (binascii.Error, ValueError):
        return None, ["corrupt base64 data"]
    if len(data) != case.size:
        return None, [f"truncated or corrupt: {len(data)} bytes, manifest has {case.size}"]
    if hashlib.sha256(data).hexdigest() != case.png_sha256:
        return None, ["corrupt: PNG file digest mismatch"]
    try:
        actual = raster_sha256(data)
    except (ValueError, zlib.error, struct.error) as error:
        return None, [f"corrupt PNG: {error}"]
    if actual != case.raster_sha256:
        return None, [f"raster digest mismatch: decoded {actual}, device logged {case.raster_sha256}"]
    return data, []


def write_png(out: Path, name: str, data: bytes) -> Path:
    """Replace out/name.png. A link already there is replaced, never written through."""
    out.mkdir(parents=True, exist_ok=True)
    target = out / f"{name}.png"
    handle, temporary = tempfile.mkstemp(dir=out, suffix=".partial")
    try:
        with os.fdopen(handle, "wb") as stream:
            stream.write(data)
        os.chmod(temporary, 0o644)
        os.replace(temporary, target)
    finally:
        Path(temporary).unlink(missing_ok=True)
    return target


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("usage: extract_golden_pngs_from_log.py <job-log> <output-dir>", file=sys.stderr)
        return 2
    out = Path(argv[2])
    try:
        manifest = read_log(Path(argv[1]))
    except OSError as error:
        print(f"cannot read the job log: {error.strerror}", file=sys.stderr)
        return 2
    if manifest is None:
        print(f"the job log is over the {MAX_INPUT_BYTES} byte limit; nothing was extracted", file=sys.stderr)
        return 1
    if not manifest.headers:
        if manifest.none_changed and not manifest.errors:
            print("no goldens changed")
            return 0
        print("\n".join([*manifest.errors, "no golden manifest found in log"]), file=sys.stderr)
        return 1
    if manifest.headers > 1:
        print("log holds more than one golden manifest; extract one job at a time", file=sys.stderr)
        return 1
    if not manifest.declared:
        print("\n".join(manifest.errors), file=sys.stderr)
        return 1
    if manifest.entries != manifest.declared or not manifest.ended:
        manifest.fail(f"manifest is truncated or repeated: {manifest.entries} of {manifest.declared} cases")

    written = 0
    for name in (name for name in NAMES if name in manifest.cases):
        case = manifest.cases[name]
        if case.status == NOT_SELECTED and not case.problems:
            print(f"{name}: not selected for this run")
            continue
        data, problems = rebuild(case)
        if data is not None:
            try:
                print(write_png(out, name, data))
                written += 1
                continue
            except OSError as error:
                problems = [f"cannot write the PNG: {error.strerror}"]
        for problem in problems:
            manifest.fail(f"{name}: {problem}")
    print(f"rebuilt {written} of {manifest.declared} changed goldens")
    for error in manifest.errors:
        print(error, file=sys.stderr)
    return 1 if manifest.errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
