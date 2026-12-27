"""Bounded, validating extraction of golden screenshots from a CI log (FIX-19)."""

import base64
import hashlib
import resource
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from tests.test_print_changed_golden_pngs import make_png

ROOT = Path(__file__).resolve().parents[1]
EXTRACT = ROOT / "scripts" / "extract_golden_pngs_from_log.py"
MEMORY_LIMIT = 512 * 1024 * 1024
TIME_LIMIT_SECONDS = 20


def limit_memory():
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT, MEMORY_LIMIT))


def header(cases, chunk_chars=4000):
    return f"GOLDEN_PNG_MANIFEST_BEGIN version=2 cases={cases} chunk_chars={chunk_chars} log_bytes=0 budget=4194304"


def case_fields(name, index, seed=None):
    """The manifest fields and chunk lines of one well formed case."""
    png, raster = make_png(seed or name)
    encoded = base64.b64encode(png).decode("ascii")
    chunks = [encoded[i : i + 4000] for i in range(0, len(encoded), 4000)]
    fields = {
        "index": str(index),
        "name": name,
        "status": "emitted",
        "bytes": str(len(png)),
        "chunks": str(len(chunks)),
        "png_sha256": hashlib.sha256(png).hexdigest(),
        "raster_sha256": raster,
    }
    lines = [
        f"GOLDEN_PNG_CHUNK name={name} index={number} total={len(chunks)} data={chunk}"
        for number, chunk in enumerate(chunks, 1)
    ]
    return png, fields, lines


def case_line(fields):
    return "GOLDEN_PNG_CASE " + " ".join(f"{key}={value}" for key, value in fields.items())


class ExtractorTestCase(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.tmp = Path(temp.name)
        self.out = self.tmp / "out"

    def extract(self, lines):
        """Run the extractor under a memory and a time limit."""
        log = self.tmp / "job.log"
        log.write_text("".join(f"2026-12-14T10:00:00.0000000Z {line}\n" for line in lines))
        return self.extract_file(log)

    def extract_file(self, log):
        return subprocess.run(
            [sys.executable, str(EXTRACT), str(log), str(self.out)],
            capture_output=True,
            text=True,
            timeout=TIME_LIMIT_SECONDS,
            preexec_fn=limit_memory,
        )

    def written(self):
        return {path.stem: path.read_bytes() for path in self.out.glob("*.png")}

    def assert_clean_failure(self, result):
        self.assertEqual(1, result.returncode, result.stderr[-2000:])
        self.assertNotIn("Traceback", result.stderr)
        self.assertLess(len(result.stdout) + len(result.stderr), 8 * 1024)


class ReportedDefectTest(ExtractorTestCase):
    """The two defects the review of 8deeaec reported (R6)."""

    def test_case_without_status_is_reported_by_name_and_the_other_is_written(self):
        good, good_fields, good_lines = case_fields("library_empty", 1)
        _, bad_fields, bad_lines = case_fields("player", 8)
        del bad_fields["status"]
        result = self.extract(
            [header(2), case_line(good_fields), case_line(bad_fields), "GOLDEN_PNG_MANIFEST_END"]
            + good_lines
            + bad_lines
        )
        self.assert_clean_failure(result)
        self.assertIn("player: ", result.stderr)
        self.assertIn("status", result.stderr)
        self.assertEqual({"library_empty": good}, self.written())

    def test_huge_declared_chunk_count_without_payload_does_not_allocate(self):
        good, good_fields, good_lines = case_fields("library_empty", 1)
        _, bad_fields, _ = case_fields("player", 8)
        bad_fields["chunks"] = str(10**12)
        result = self.extract(
            [header(2), case_line(good_fields), case_line(bad_fields), "GOLDEN_PNG_MANIFEST_END"] + good_lines
        )
        self.assert_clean_failure(result)
        self.assertIn("player: ", result.stderr)
        self.assertEqual({"library_empty": good}, self.written())


if __name__ == "__main__":
    unittest.main()
