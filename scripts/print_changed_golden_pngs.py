#!/usr/bin/env python3
"""Print changed golden screenshots into the CI log as base64, for review on any ref.

Artifacts are uploaded only on tag runs (docs/CI_ARTIFACT_TAG_POLICY.md), so a golden
that changes on a branch run would otherwise leave nothing to review. This prints a
manifest of every changed golden and then each PNG as numbered chunks, to be rebuilt
locally with `scripts/extract_golden_pngs_from_log.py`. Only the fixed golden fixtures
named in `verify_android_golden_exports.NAMES` are ever printed.

Usage: print_changed_golden_pngs.py <results-root> <goldens-dir> [--cases SPEC]

SPEC (or the GOLDEN_PNG_CASES environment variable) selects a subset: comma-separated
case names and/or 1-based index ranges into NAMES, for example `player,13-16`.
GOLDEN_PNG_LOG_BUDGET lowers the log budget in bytes. The format and its limits are in
golden_log_protocol.py, which the extractor shares.

Exit status: 0 everything selected was printed, 1 the export is incomplete, 2 bad usage.
The smoke workflow ignores this status so that the golden failure stays the job's result.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import os
import re
import sys
from pathlib import Path

from golden_log_protocol import (
    CHUNK_CHARS,
    LINE_OVERHEAD,
    MAX_LOG_BYTES,
    MAX_PIXELS,
    MAX_PNG_BYTES,
    NAMES,
    PNG_SIGNATURE,
    VERSION,
    chunk_line,
    png_dimensions,
)

CHANGED = re.compile(r"Golden '([^'\n]+)' changed")
DIGEST = re.compile(r"[0-9a-f]{64}")

def changed_goldens(results_root: Path) -> list[str]:
    names: set[str] = set()
    if results_root.exists():
        for path in sorted(results_root.rglob("*.xml")):
            text = path.read_text(encoding="utf-8", errors="replace")
            # The XML may escape the quotes around the case name.
            names.update(CHANGED.findall(text.replace("&apos;", "'")))
    known = [name for name in NAMES if name in names]
    return known + sorted(names - set(NAMES))


def parse_selection(spec: str) -> set[str]:
    selected: set[str] = set()
    for item in filter(None, (part.strip() for part in spec.split(","))):
        if match := re.fullmatch(r"(\d+)(?:-(\d+))?", item):
            first, last = int(match.group(1)), int(match.group(2) or match.group(1))
            if not 1 <= first <= last <= len(NAMES):
                raise ValueError(f"index range {item} is outside 1-{len(NAMES)}")
            selected.update(NAMES[first - 1 : last])
        elif item in NAMES:
            selected.add(item)
        else:
            raise ValueError("a selected case is not a golden fixture")
    if not selected:
        raise ValueError("the selection names no case")
    return selected


def raster_digest(goldens_dir: Path, name: str) -> str | None:
    """The ARGB raster digest the device wrote for this capture."""
    for filename in (f"{name}.sha256", f"{name}.sha256.txt", "golden-raster-sha256.txt"):
        path = goldens_dir / filename
        if path.is_file() and not path.is_symlink():
            for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
                key, _, value = line.strip().partition("=")
                if key == name and DIGEST.fullmatch(value):
                    return value
    return None


def load_case(goldens_dir: Path, name: str) -> dict:
    case = {"name": name, "index": NAMES.index(name) + 1}
    png = goldens_dir / f"{name}.png"
    if png.is_symlink() or not png.is_file():
        return case | {"status": "missing_png"}
    size = png.stat().st_size
    if size > MAX_PNG_BYTES:
        return case | {"status": "too_large", "bytes": size}
    data = png.read_bytes()
    if not data.startswith(PNG_SIGNATURE):
        return case | {"status": "not_png"}
    dimensions = png_dimensions(data)
    if dimensions is None:
        return case | {"status": "not_png"}
    if not 0 < dimensions[0] * dimensions[1] <= MAX_PIXELS:
        return case | {"status": "too_large", "bytes": size}
    raster = raster_digest(goldens_dir, name)
    if raster is None:
        return case | {"status": "missing_raster_digest"}
    encoded = base64.b64encode(data).decode("ascii")
    chunks = [encoded[i : i + CHUNK_CHARS] for i in range(0, len(encoded), CHUNK_CHARS)]
    lines = [
        chunk_line(name, number, len(chunks), chunk)
        for number, chunk in enumerate(chunks, 1)
    ]
    return case | {
        "status": "emitted",
        "bytes": len(data),
        "png_sha256": hashlib.sha256(data).hexdigest(),
        "raster_sha256": raster,
        "lines": lines,
    }


def manifest_line(case: dict) -> str:
    fields = [f"index={case['index']}", f"name={case['name']}", f"status={case['status']}"]
    if "lines" in case:
        fields += [
            f"bytes={case['bytes']}",
            f"chunks={len(case['lines'])}",
            f"png_sha256={case['png_sha256']}",
            f"raster_sha256={case['raster_sha256']}",
        ]
    return "GOLDEN_PNG_CASE " + " ".join(fields)


def export(changed: list[str], goldens_dir: Path, selected: set[str] | None, budget: int) -> int:
    refused = [name for name in changed if name not in NAMES]
    if refused:
        # The name itself is not echoed: it did not come from the fixture list.
        print(f"GOLDEN_PNG_REFUSED count={len(refused)} reason=not_a_golden_fixture")
    cases = []
    used = 0
    for name in changed:
        if name not in NAMES:
            continue
        if selected is not None and name not in selected:
            cases.append({"name": name, "index": NAMES.index(name) + 1, "status": "not_selected"})
            continue
        case = load_case(goldens_dir, name)
        if case["status"] == "emitted":
            cost = sum(len(line) + LINE_OVERHEAD for line in case["lines"])
            if used + cost > budget:
                case["status"] = "over_budget"
                del case["lines"]
            else:
                used += cost
        cases.append(case)

    print(
        f"GOLDEN_PNG_MANIFEST_BEGIN version={VERSION} cases={len(cases)} chunk_chars={CHUNK_CHARS} "
        f"log_bytes={used} budget={budget}"
    )
    for case in cases:
        print(manifest_line(case))
    print("GOLDEN_PNG_MANIFEST_END")
    for case in cases:
        for line in case.get("lines", ()):
            print(line)

    emitted = [case["name"] for case in cases if case["status"] == "emitted"]
    failed = [case["name"] for case in cases if case["status"] not in ("emitted", "not_selected")]
    print(f"GOLDEN_PNG_SUMMARY emitted={','.join(emitted) or '-'} not_emitted={','.join(failed) or '-'}")
    if failed:
        print(
            f"GOLDEN_PNG_INCOMPLETE {len(failed)} selected case(s) were not printed. To collect them: "
            f"gh workflow run android-smoke.yml --ref <branch> -f golden_png_cases={','.join(failed)}"
        )
    return 1 if failed or refused else 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Print changed golden PNGs into the log.")
    parser.add_argument("results_root", type=Path)
    parser.add_argument("goldens_dir", type=Path)
    parser.add_argument("--cases", default=os.environ.get("GOLDEN_PNG_CASES", ""))
    args = parser.parse_args(argv[1:])
    try:
        selected = parse_selection(args.cases) if args.cases.strip() else None
        budget = int(os.environ.get("GOLDEN_PNG_LOG_BUDGET") or MAX_LOG_BYTES)
        if not 0 < budget <= MAX_LOG_BYTES:
            raise ValueError(f"the log budget must be 1 to {MAX_LOG_BYTES} bytes")
    except ValueError as error:
        print(f"GOLDEN_PNG_BAD_REQUEST {error}")
        return 2
    changed = changed_goldens(args.results_root)
    if not changed:
        print("GOLDEN_PNG_NONE no changed goldens found")
        return 0
    return export(changed, args.goldens_dir, selected, budget)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
