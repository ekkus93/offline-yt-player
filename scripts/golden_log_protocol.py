"""The format and limits of golden screenshots carried in a CI job log.

print_changed_golden_pngs.py writes it and extract_golden_pngs_from_log.py reads it.
Both take every limit from here, and the fixture allowlist from
verify_android_golden_exports.NAMES, so the two cannot drift apart.
"""

from __future__ import annotations

import struct

from verify_android_golden_exports import NAMES, PNG_SIGNATURE

VERSION = 2
# One golden PNG.
MAX_PNG_BYTES = 512 * 1024
# Its decoded size, which also bounds the raster check. The pinned goldens are 320x640.
MAX_PIXELS = 4 * 1024 * 1024
CHUNK_CHARS = 4000
# Image lines of one job log, counted as line_cost does. All 20 screens were about 1.4 MB
# of base64 in December 2026. This is our own bound, not a documented GitHub limit.
MAX_LOG_BYTES = 4 * 1024 * 1024
# GitHub's timestamp prefix plus the newline.
LINE_OVERHEAD = 30
# What the extractor reads: one line, and the whole saved log.
MAX_LINE_BYTES = 16 * 1024
MAX_INPUT_BYTES = 64 * 1024 * 1024

# Case statuses in the manifest. Only an emitted case has chunks.
EMITTED = "emitted"
NOT_SELECTED = "not_selected"
STATUSES = (
    EMITTED, NOT_SELECTED, "missing_png", "too_large", "not_png", "missing_raster_digest", "over_budget",
)


def encoded_chars(size: int) -> int:
    """Length of the base64 text of `size` bytes."""
    return 4 * ((size + 2) // 3)


def chunk_count(size: int) -> int:
    return (encoded_chars(size) + CHUNK_CHARS - 1) // CHUNK_CHARS


def chunk_line(name: str, number: int, total: int, data: str) -> str:
    return f"GOLDEN_PNG_CHUNK name={name} index={number} total={total} data={data}"


def line_cost(name: str, size: int) -> int:
    """Log bytes the chunk lines of one `size` byte PNG take."""
    total = chunk_count(size)
    fixed = sum(len(chunk_line(name, number, total, "")) + LINE_OVERHEAD for number in range(1, total + 1))
    return fixed + encoded_chars(size)


def png_dimensions(data: bytes) -> tuple[int, int] | None:
    """Width and height from the header that must open a PNG, or None."""
    start = len(PNG_SIGNATURE)
    if not data.startswith(PNG_SIGNATURE) or data[start : start + 8] != b"\x00\x00\x00\rIHDR" or len(data) < start + 16:
        return None
    return struct.unpack(">II", data[start + 8 : start + 16])
