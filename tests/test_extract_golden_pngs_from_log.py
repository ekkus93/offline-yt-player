"""Bounded, validating extraction of golden screenshots from a CI log (FIX-19)."""

import base64
import hashlib
import resource
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

from tests.test_print_changed_golden_pngs import make_png

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import extract_golden_pngs_from_log as extractor  # noqa: E402
import golden_log_protocol as protocol  # noqa: E402
import print_changed_golden_pngs as printer  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
EXTRACT = ROOT / "scripts" / "extract_golden_pngs_from_log.py"
MEMORY_LIMIT = 512 * 1024 * 1024
TIME_LIMIT_SECONDS = 20


def limit_memory():
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT, MEMORY_LIMIT))


def header(cases, chunk_chars=4000, version=2, log_bytes=0, budget=4194304):
    return (
        f"GOLDEN_PNG_MANIFEST_BEGIN version={version} cases={cases} chunk_chars={chunk_chars} "
        f"log_bytes={log_bytes} budget={budget}"
    )


def case_fields(name, index, png=None, raster=None):
    """The manifest fields and chunk lines of one well formed case."""
    if png is None:
        png, raster = make_png(name)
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


class TwoCaseLog(ExtractorTestCase):
    """A good case followed by a case the test damages."""

    def setUp(self):
        super().setUp()
        self.good, self.good_fields, self.good_lines = case_fields("library_empty", 1)
        self.bad, self.fields, self.chunks = case_fields("player", 8)
        self.assertGreater(len(self.chunks), 2)

    def lines(self, fields=None, chunks=None, first=None):
        return [
            first or header(2),
            case_line(self.good_fields),
            case_line(self.fields if fields is None else fields),
            "GOLDEN_PNG_MANIFEST_END",
            *self.good_lines,
            *(self.chunks if chunks is None else chunks),
        ]

    def assert_only_player_fails(self, lines, message):
        result = self.extract(lines)
        self.assert_clean_failure(result)
        self.assertIn(message, result.stderr)
        self.assertEqual({"library_empty": self.good}, self.written())
        return result


class ManifestValidationTest(TwoCaseLog):
    def test_the_well_formed_log_passes(self):
        result = self.extract(self.lines())
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"library_empty": self.good, "player": self.bad}, self.written())

    def test_each_required_field_must_be_present_and_not_empty(self):
        for key in ("index", "status", "bytes", "chunks", "png_sha256", "raster_sha256"):
            without = {k: v for k, v in self.fields.items() if k != key}
            for label, fields in (("absent", without), ("empty", {**self.fields, key: ""})):
                with self.subTest(key=key, state=label):
                    self.assert_only_player_fails(self.lines(fields), f"player: rejected manifest entry: missing {key}")

    def test_bad_field_values_are_refused_before_any_chunk_is_kept(self):
        size, total = int(self.fields["bytes"]), int(self.fields["chunks"])
        for change, message in (
            ({"status": "printed"}, "unknown status"),
            ({"index": "9"}, "index does not belong"),
            ({"bytes": "0"}, "bytes is not a positive number"),
            ({"bytes": "-5"}, "bytes is not a positive number"),
            ({"bytes": "1e9"}, "bytes is not a positive number"),
            ({"bytes": "9" * 5000}, "bytes is not a positive number"),
            ({"bytes": str(10**12)}, "bytes is over the 524288 limit"),
            ({"bytes": str(protocol.MAX_PNG_BYTES + 1)}, "bytes is over the 524288 limit"),
            ({"bytes": str(size + 3000)}, "inconsistent sizes"),
            ({"chunks": "0"}, "chunks is not a positive number"),
            ({"chunks": str(total - 1)}, "inconsistent sizes"),
            ({"chunks": str(total + 1)}, "inconsistent sizes"),
            ({"chunks": str(10**12)}, "inconsistent sizes"),
            ({"chunks": "9" * 5000}, "chunks is not a positive number"),
            ({"png_sha256": "abc"}, "png_sha256 is not a SHA-256"),
            ({"raster_sha256": "G" * 64}, "raster_sha256 is not a SHA-256"),
            ({"note": "x"}, "unexpected field"),
        ):
            with self.subTest(message=message, key=next(iter(change))):
                self.assert_only_player_fails(self.lines({**self.fields, **change}), message)
        with self.subTest("repeated field"):
            lines = self.lines()
            lines[2] += " bytes=1"
            self.assert_only_player_fails(lines, "duplicate or stray field")

    def test_status_that_was_not_printed_is_incomplete_evidence(self):
        for status in ("missing_png", "too_large", "not_png", "missing_raster_digest", "over_budget"):
            with self.subTest(status):
                fields = {"index": "8", "name": "player", "status": status}
                self.assert_only_player_fails(self.lines(fields, []), f"player: not printed by CI ({status})")

    def test_case_listed_twice_is_refused(self):
        lines = self.lines(first=header(3))
        lines.insert(3, case_line(self.fields))
        self.assert_only_player_fails(lines, "player: listed twice")

    def test_bad_header_refuses_the_whole_log(self):
        for first, message in (
            (header(0), "case count"),
            (header(25), "case count"),
            (header(10**8), "case count"),
            (header(10**12), "malformed"),
            (header("9" * 5000), "malformed"),
            (header(2, chunk_chars=0), "chunk width"),
            (header(2, chunk_chars=8000), "chunk width"),
            (header(2, version=3), "version"),
            (header(2, budget=protocol.MAX_LOG_BYTES + 1), "budget"),
            (header(2, log_bytes=200, budget=100), "budget"),
        ):
            with self.subTest(message=message, first=first[:80]):
                result = self.extract(self.lines(first=first))
                self.assert_clean_failure(result)
                self.assertIn(message, result.stderr)
                self.assertEqual({}, self.written())

    def test_header_and_counts_without_any_payload(self):
        fields = {**self.fields, "bytes": str(10**12), "chunks": str(10**12)}
        result = self.extract([header(24), case_line(fields)])
        self.assert_clean_failure(result)
        self.assertIn("1 of 24 cases", result.stderr)
        self.assertEqual({}, self.written())

    def test_declared_images_may_not_exceed_the_log_budget(self):
        cost = protocol.line_cost("library_empty", len(self.good))
        self.assert_only_player_fails(self.lines(first=header(2, budget=cost + 10)), "exceed the log budget")

    def test_aggregate_limit_holds_for_maximum_sized_cases(self):
        fields = [
            {
                **self.fields,
                "name": name,
                "index": str(index),
                "bytes": str(protocol.MAX_PNG_BYTES),
                "chunks": str(protocol.chunk_count(protocol.MAX_PNG_BYTES)),
            }
            for index, name in enumerate(protocol.NAMES, 1)
        ]
        result = self.extract([header(24), *map(case_line, fields), "GOLDEN_PNG_MANIFEST_END"])
        self.assert_clean_failure(result)
        refused = result.stderr.count("exceed the log budget")
        fit = protocol.MAX_LOG_BYTES // protocol.line_cost("player", protocol.MAX_PNG_BYTES)
        self.assertEqual(24 - fit, refused)


class ChunkValidationTest(TwoCaseLog):
    def test_damaged_chunk_sets(self):
        chunks, total = self.chunks, len(self.chunks)
        head, data = chunks[1].split("data=")
        flipped = f"{head}data={'B' if data[0] == 'A' else 'A'}{data[1:]}"
        for label, damaged, message in (
            ("none", [], f"missing {total} of {total} chunks"),
            ("one gone", chunks[:1] + chunks[2:], f"missing 1 of {total} chunks (2)"),
            ("duplicate", chunks[:2] + chunks[1:], "repeated chunk 2"),
            ("conflicting duplicate", chunks + [flipped], "repeated chunk 2"),
            ("short", [chunks[0][:-4], *chunks[1:]], "truncated or padded chunk 1"),
            ("long", [chunks[0] + "AAAA", *chunks[1:]], "truncated or padded chunk 1"),
            ("short last", [*chunks[:-1], chunks[-1][:-4]], f"truncated or corrupt chunk {total}"),
            ("out of range", chunks + [protocol.chunk_line("player", total + 1, total, "AAAA")], "corrupt chunk numbering"),
            ("zero", chunks + [protocol.chunk_line("player", 0, total, "AAAA")], "corrupt chunk numbering"),
            ("huge total", [chunks[0].replace(f"total={total}", "total=999999999"), *chunks[1:]], "corrupt chunk numbering"),
            ("malformed", [chunks[0].replace("index=1", "index=one"), *chunks[1:]], "malformed chunk line"),
            ("corrupt", [chunks[0], flipped, *chunks[2:]], "PNG file digest mismatch"),
        ):
            with self.subTest(label):
                self.assert_only_player_fails(self.lines(chunks=damaged), message)

    def test_log_truncated_anywhere_writes_only_whole_cases(self):
        lines = self.lines()
        cuts = [1, 2, 3, 4, 5, len(lines) - len(self.chunks) + 1, len(lines) - 1]
        for cut in cuts:
            for partial in ("", lines[cut][: len(lines[cut]) // 2]):
                with self.subTest(cut=cut, mid_line=bool(partial)):
                    result = self.extract(lines[:cut] + ([partial] if partial else []))
                    self.assert_clean_failure(result)
                    for name, data in self.written().items():
                        self.assertEqual({"library_empty": self.good, "player": self.bad}[name], data)
                    self.assertNotIn("player", self.written())

    def test_chunks_for_a_case_that_was_not_printed_or_listed(self):
        fields = {"index": "8", "name": "player", "status": "not_selected"}
        self.assert_only_player_fails(self.lines(fields), "says was not printed")
        extra = protocol.chunk_line("add_invalid", 1, 1, "AAAA")
        result = self.extract(self.lines() + [extra])
        self.assert_clean_failure(result)
        self.assertIn("add_invalid: refused chunks for a case the manifest does not list", result.stderr)

    def test_image_over_the_pixel_limit_is_not_decoded(self):
        def chunk(kind, body):
            return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

        png = (
            protocol.PNG_SIGNATURE
            + chunk(b"IHDR", struct.pack(">IIBBBBB", 20000, 20000, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(1024 * 1024)))
        )
        _, fields, chunks = case_fields("player", 8, png, "0" * 64)
        self.assert_only_player_fails(self.lines(fields, chunks), "unsupported PNG layout")


class InputBoundTest(TwoCaseLog):
    def test_long_unrelated_lines_are_skipped(self):
        result = self.extract(["x" * (4 * protocol.MAX_LINE_BYTES), *self.lines()])
        self.assertEqual(0, result.returncode, result.stderr)

    def test_oversized_marker_line_is_refused(self):
        lines = self.lines()
        lines[-1] += "A" * protocol.MAX_LINE_BYTES
        self.assert_only_player_fails(lines, "refused a marker line longer than")

    def test_one_line_larger_than_the_memory_limit_is_not_buffered(self):
        log = self.tmp / "job.log"
        with log.open("wb") as stream:
            stream.write(b"GOLDEN_PNG_CHUNK name=player data=")
            stream.truncate(protocol.MAX_INPUT_BYTES - 1)
        result = self.extract_file(log)
        self.assert_clean_failure(result)
        self.assertIn("marker line longer", result.stderr)

    def test_log_over_the_total_limit_is_refused(self):
        log = self.tmp / "job.log"
        with log.open("wb") as stream:
            stream.truncate(4 * MEMORY_LIMIT)
        result = self.extract_file(log)
        self.assert_clean_failure(result)
        self.assertIn("byte limit", result.stderr)
        self.assertEqual({}, self.written())

    def test_diagnostics_stay_bounded_and_do_not_repeat_the_log(self):
        noise = [f"GOLDEN_PNG_CHUNK name=secret{i} index=1 total=1 data=AAAA" for i in range(2000)]
        noise += [f"GOLDEN_PNG_CASE index=1 name=secret{i} status=secret" for i in range(2000)]
        noise += [protocol.chunk_line("player", i, 999, "secret") for i in range(2000)]
        lines = self.lines({**self.fields, "status": "secret" * 1000}, [])
        result = self.extract(lines[:4] + noise + lines[4:])
        self.assert_clean_failure(result)
        self.assertNotIn("secret", result.stdout + result.stderr)

    def test_unreadable_log_is_a_usage_failure(self):
        result = self.extract_file(self.tmp / "absent.log")
        self.assertEqual(2, result.returncode)
        self.assertNotIn("Traceback", result.stderr)


class OutputSafetyTest(TwoCaseLog):
    def test_non_fixture_names_never_reach_the_file_system(self):
        for name in ("../escape", "/abs/escape", "player/../../escape", "private_library", "."):
            with self.subTest(name):
                fields = {**self.fields, "name": name}
                chunks = [line.replace("name=player", f"name={name}") for line in self.chunks]
                result = self.assert_only_player_fails(self.lines(fields, chunks), "not a golden fixture")
                self.assertNotIn("escape", result.stderr)
                self.assertEqual({"job.log", "out"}, {path.name for path in self.tmp.iterdir()})

    def test_a_link_in_the_output_directory_is_replaced_not_followed(self):
        outside = self.tmp / "outside"
        outside.write_bytes(b"keep")
        self.out.mkdir()
        (self.out / "player.png").symlink_to(outside)
        self.assertEqual(0, self.extract(self.lines()).returncode)
        self.assertEqual(b"keep", outside.read_bytes())
        self.assertFalse((self.out / "player.png").is_symlink())

    def test_a_case_that_cannot_be_written_does_not_stop_the_others(self):
        (self.out / "library_empty.png").mkdir(parents=True)
        result = self.extract(self.lines())
        self.assert_clean_failure(result)
        self.assertIn("library_empty: cannot write the PNG", result.stderr)
        self.assertEqual(self.bad, (self.out / "player.png").read_bytes())
        self.assertEqual([], list(self.out.glob("*.partial")))


class SubsetRecoveryTest(ExtractorTestCase):
    """docs/CI_ARTIFACT_TAG_POLICY.md: collect the rest of a cut-off export by index range."""

    def test_fixed_ranges_complete_a_truncated_export(self):
        results = self.tmp / "results"
        goldens = self.tmp / "goldens"
        results.mkdir()
        goldens.mkdir()
        pngs, failures = {}, ""
        for name in protocol.NAMES:
            pngs[name], raster = make_png(name)
            (goldens / f"{name}.png").write_bytes(pngs[name])
            (goldens / f"{name}.sha256").write_text(f"{name}={raster}\n")
            failures += f"<testcase><failure>Golden '{name}' changed</failure></testcase>"
        (results / "TEST.xml").write_text(f"<testsuite>{failures}</testsuite>")

        def export(*args):
            command = [sys.executable, printer.__file__, str(results), str(goldens), *args]
            return subprocess.run(command, capture_output=True, text=True, check=True).stdout.splitlines()

        first = export()
        self.assertEqual(1, self.extract(first[: len(first) // 2]).returncode)
        self.assertTrue(0 < len(self.written()) < 24)
        for spec in ("1-6", "7-12", "13-18", "19-24"):
            with self.subTest(spec):
                self.assertEqual(export("--cases", spec), export("--cases", spec))
                result = self.extract(export("--cases", spec))
                self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(pngs, self.written())


class SharedProtocolTest(unittest.TestCase):
    def test_printer_and_extractor_take_every_limit_from_one_module(self):
        shared = (
            "NAMES", "VERSION", "CHUNK_CHARS", "MAX_PNG_BYTES", "MAX_PIXELS", "MAX_LOG_BYTES",
            "MAX_LINE_BYTES", "MAX_INPUT_BYTES", "LINE_OVERHEAD",
        )
        for module in (printer, extractor):
            source = Path(module.__file__).read_text()
            for name in shared:
                with self.subTest(module=module.__name__, name=name):
                    self.assertNotRegex(source, rf"(?m)^{name}\s*=")
                    if hasattr(module, name):
                        self.assertIs(getattr(protocol, name), getattr(module, name))

    def test_largest_printed_line_is_readable(self):
        total = protocol.chunk_count(protocol.MAX_PNG_BYTES)
        longest = max(protocol.NAMES, key=len)
        line = protocol.chunk_line(longest, total, total, "A" * protocol.CHUNK_CHARS)
        # Room for `gh run view --log` columns and the timestamp.
        self.assertLess(len(line) + 1024, protocol.MAX_LINE_BYTES)
        self.assertLess(protocol.MAX_LOG_BYTES * 4, protocol.MAX_INPUT_BYTES)

    def test_printer_cannot_be_told_to_exceed_the_log_budget(self):
        with tempfile.TemporaryDirectory() as tmp:
            for budget in (str(protocol.MAX_LOG_BYTES + 1), "0", "-1", "9" * 5000):
                with self.subTest(budget=budget[:20]):
                    result = subprocess.run(
                        [sys.executable, printer.__file__, tmp, tmp],
                        capture_output=True, text=True, env={"GOLDEN_PNG_LOG_BUDGET": budget},
                    )
                    self.assertEqual(2, result.returncode, result.stdout + result.stderr)

    def test_printer_does_not_print_an_image_the_extractor_would_refuse(self):
        with tempfile.TemporaryDirectory() as tmp:
            png = protocol.PNG_SIGNATURE + b"\x00\x00\x00\rIHDR" + struct.pack(">II", 20000, 20000)
            Path(tmp, "player.png").write_bytes(png)
            self.assertEqual("too_large", printer.load_case(Path(tmp), "player")["status"])
            Path(tmp, "player.png").write_bytes(protocol.PNG_SIGNATURE + b"short")
            self.assertEqual("not_png", printer.load_case(Path(tmp), "player")["status"])


if __name__ == "__main__":
    unittest.main()
