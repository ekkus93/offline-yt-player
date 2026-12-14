#!/usr/bin/env python3
"""Rebuild golden PNGs printed by print_changed_golden_pngs.py from a saved CI job log.

Usage: extract_golden_pngs_from_log.py <job-log> <output-dir>
GitHub prefixes each log line with a timestamp; anything before the marker is ignored.
"""

from __future__ import annotations

import base64
import hashlib
import re
import sys
from pathlib import Path

BEGIN = re.compile(r"GOLDEN_PNG_BEGIN name=([a-z0-9_]+) bytes=(\d+) file_sha256=([0-9a-f]{64})")
DATA = re.compile(r"GOLDEN_PNG_DATA ([A-Za-z0-9+/=]+)")
END = re.compile(r"GOLDEN_PNG_END name=([a-z0-9_]+)")


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("usage: extract_golden_pngs_from_log.py <job-log> <output-dir>", file=sys.stderr)
        return 2
    out = Path(argv[2])
    out.mkdir(parents=True, exist_ok=True)
    current: tuple[str, int, str] | None = None
    chunks: list[str] = []
    written = 0
    for line in Path(argv[1]).read_text(encoding="utf-8", errors="replace").splitlines():
        if match := BEGIN.search(line):
            current = (match.group(1), int(match.group(2)), match.group(3))
            chunks = []
        elif current and (match := DATA.search(line)):
            chunks.append(match.group(1))
        elif current and (match := END.search(line)) and match.group(1) == current[0]:
            name, size, digest = current
            data = base64.b64decode("".join(chunks))
            if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
                print(f"corrupt {name}: size or file hash mismatch", file=sys.stderr)
                return 1
            (out / f"{name}.png").write_bytes(data)
            print(out / f"{name}.png")
            written += 1
            current = None
    if written == 0:
        print("no golden PNGs found in log", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
