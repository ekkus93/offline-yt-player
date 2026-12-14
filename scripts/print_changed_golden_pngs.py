#!/usr/bin/env python3
"""Print changed golden screenshots into the CI log as base64, for review on any ref.

Artifacts are uploaded only on tag runs (docs/CI_ARTIFACT_TAG_POLICY.md), so a golden
that changes on a branch run would otherwise leave nothing to review. This prints each
changed golden's PNG between markers so it can be rebuilt locally with
`scripts/extract_golden_pngs_from_log.py`. Golden screens use fixed fixture data only.
"""

from __future__ import annotations

import base64
import hashlib
import re
import sys
from pathlib import Path

CHANGED = re.compile(r"Golden '([a-z0-9_]+)' changed")
MAX_GOLDENS = 6
MAX_PNG_BYTES = 512 * 1024
LINE_WIDTH = 120


def changed_goldens(results_root: Path) -> list[str]:
    names: list[str] = []
    if not results_root.exists():
        return names
    for path in sorted(results_root.rglob("*.xml")):
        for name in CHANGED.findall(path.read_text(encoding="utf-8", errors="replace")):
            if name not in names:
                names.append(name)
    return names


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("usage: print_changed_golden_pngs.py <results-root> <goldens-dir>", file=sys.stderr)
        return 2
    results_root, goldens_dir = Path(argv[1]), Path(argv[2])
    names = changed_goldens(results_root)
    if not names:
        print("GOLDEN_PNG_NONE no changed goldens found")
        return 0
    for name in names[:MAX_GOLDENS]:
        png = goldens_dir / f"{name}.png"
        if not png.is_file():
            print(f"GOLDEN_PNG_MISSING name={name}")
            continue
        data = png.read_bytes()
        if len(data) > MAX_PNG_BYTES:
            print(f"GOLDEN_PNG_TOO_LARGE name={name} bytes={len(data)}")
            continue
        digest = hashlib.sha256(data).hexdigest()
        print(f"GOLDEN_PNG_BEGIN name={name} bytes={len(data)} file_sha256={digest}")
        encoded = base64.b64encode(data).decode("ascii")
        for start in range(0, len(encoded), LINE_WIDTH):
            print(f"GOLDEN_PNG_DATA {encoded[start:start + LINE_WIDTH]}")
        print(f"GOLDEN_PNG_END name={name}")
    if len(names) > MAX_GOLDENS:
        print(f"GOLDEN_PNG_SKIPPED count={len(names) - MAX_GOLDENS}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
