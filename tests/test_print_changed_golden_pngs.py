import hashlib
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

from scripts.verify_android_golden_exports import NAMES

ROOT = Path(__file__).resolve().parents[1]
PRINT = ROOT / "scripts" / "print_changed_golden_pngs.py"
EXTRACT = ROOT / "scripts" / "extract_golden_pngs_from_log.py"
WORKFLOW = ROOT / ".github" / "workflows" / "android-smoke.yml"
WIDTH, HEIGHT = 64, 40


def run(*args, **env):
    clean = {key: value for key, value in os.environ.items() if not key.startswith("GOLDEN_PNG_")}
    return subprocess.run([sys.executable, *map(str, args)], capture_output=True, text=True, env=clean | env)


def make_png(seed, channels=4):
    """A noisy image using all five PNG filters, and its ARGB raster digest."""
    noise = hashlib.shake_256(str(seed).encode()).digest(WIDTH * HEIGHT * channels)
    stride = WIDTH * channels
    previous = bytes(stride)
    filtered = bytearray()
    digest = hashlib.sha256(struct.pack(">II", WIDTH, HEIGHT))
    for y in range(HEIGHT):
        row = noise[y * stride : (y + 1) * stride]
        kind = y % 5
        filtered.append(kind)
        for i, value in enumerate(row):
            a = row[i - channels] if i >= channels else 0
            b = previous[i]
            c = previous[i - channels] if i >= channels else 0
            paeth = min((a, b, c), key=lambda option: abs(a + b - c - option))
            filtered.append((value - (0, a, b, (a + b) // 2, paeth)[kind]) & 255)
        for x in range(WIDTH):
            pixel = row[x * channels : (x + 1) * channels]
            digest.update(bytes([pixel[3] if channels == 4 else 255]) + pixel[:3])
        previous = row

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    png = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", WIDTH, HEIGHT, 8, 6 if channels == 4 else 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(bytes(filtered)))
        + chunk(b"IEND", b"")
    )
    return png, digest.hexdigest()


class GoldenLogExportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.tmp = Path(temp.name)
        self.goldens = self.tmp / "goldens"
        self.goldens.mkdir()
        self.results = self.tmp / "results" / "connected"
        self.results.mkdir(parents=True)
        self.out = self.tmp / "out"
        self.pngs = {}

    def fail_cases(self, names):
        """Write the evidence the device and Gradle leave for these changed goldens."""
        failures = ""
        for name in names:
            png, raster = make_png(name)
            self.pngs[name] = png
            (self.goldens / f"{name}.png").write_bytes(png)
            (self.goldens / f"{name}.sha256.txt").write_text(f"{name}={raster}\n")
            failures += f"<testcase><failure>AssertionError: Golden '{name}' changed. actual=abc</failure></testcase>"
        (self.results / "TEST-device.xml").write_text(f"<testsuite>{failures}</testsuite>")

    def print_log(self, *args, **env):
        return run(PRINT, self.results.parent, self.goldens, *args, **env)

    def extract(self, lines):
        log = self.tmp / "job.log"
        log.write_text("".join(f"smoke\tstep\t2026-12-14T10:00:00.0000000Z {line}\n" for line in lines))
        return run(EXTRACT, log, self.out)

    def written(self):
        return {path.stem: path.read_bytes() for path in self.out.glob("*.png")}

    def chunk_positions(self, lines, name):
        return [i for i, line in enumerate(lines) if line.startswith(f"GOLDEN_PNG_CHUNK name={name} ")]

    def assert_only_fails(self, lines, bad, message, good):
        result = self.extract(lines)
        self.assertEqual(1, result.returncode, result.stdout)
        self.assertIn(f"{bad}: ", result.stderr)
        self.assertIn(message, result.stderr)
        self.assertEqual({good: self.pngs[good]}, self.written())

    def round_trip(self, count):
        names = NAMES[:count]
        self.fail_cases(names)
        printed = self.print_log()
        self.assertEqual(0, printed.returncode, printed.stdout + printed.stderr)
        extracted = self.extract(printed.stdout.splitlines())
        self.assertEqual(0, extracted.returncode, extracted.stderr)
        self.assertEqual({name: self.pngs[name] for name in names}, self.written())
        return printed.stdout.splitlines()

    def test_no_changed_cases(self):
        printed = self.print_log()
        self.assertEqual(0, printed.returncode)
        self.assertIn("GOLDEN_PNG_NONE", printed.stdout)
        self.assertEqual(0, self.extract(printed.stdout.splitlines()).returncode)
        self.assertEqual({}, self.written())

    def test_one_changed_case(self):
        self.round_trip(1)

    def test_six_changed_cases(self):
        self.round_trip(6)

    def test_twelve_changed_cases(self):
        self.round_trip(12)

    def test_all_changed_cases_with_manifest_first_and_bounded_chunks(self):
        lines = self.round_trip(len(NAMES))
        self.assertEqual(20, len(NAMES))
        self.assertTrue(lines[0].startswith("GOLDEN_PNG_MANIFEST_BEGIN version=2 cases=20 "))
        self.assertEqual("GOLDEN_PNG_MANIFEST_END", lines[21])
        for line in lines[1:21]:
            for field in ("name=", "bytes=", "chunks=", "png_sha256=", "raster_sha256="):
                self.assertIn(field, line)
        chunks = [line for line in lines if line.startswith("GOLDEN_PNG_CHUNK ")]
        self.assertGreater(len(chunks), 20)
        self.assertLessEqual(max(map(len, chunks)), 4100)

    def test_opaque_rgb_png(self):
        png, raster = make_png("rgb", channels=3)
        self.fail_cases(["player"])
        (self.goldens / "player.png").write_bytes(png)
        (self.goldens / "player.sha256.txt").write_text(f"player={raster}\n")
        self.assertEqual(0, self.extract(self.print_log().stdout.splitlines()).returncode)
        self.assertEqual({"player": png}, self.written())

    def two_cases(self):
        self.fail_cases(["library_empty", "player"])
        lines = self.print_log().stdout.splitlines()
        return lines, self.chunk_positions(lines, "player")

    def test_missing_chunk(self):
        lines, positions = self.two_cases()
        del lines[positions[1]]
        self.assert_only_fails(lines, "player", "missing 1 of", "library_empty")

    def test_log_cut_off_mid_image(self):
        lines, positions = self.two_cases()
        self.assert_only_fails(lines[: positions[1]], "player", "chunks", "library_empty")

    def test_truncated_chunk(self):
        lines, positions = self.two_cases()
        lines[positions[0]] = lines[positions[0]][:-8]
        self.assert_only_fails(lines, "player", "truncated or padded chunk 1", "library_empty")

    def test_truncated_last_chunk(self):
        lines, positions = self.two_cases()
        lines[positions[-1]] = lines[positions[-1]][:-8]
        self.assert_only_fails(lines, "player", "truncated or corrupt", "library_empty")

    def test_repeated_chunk(self):
        lines, positions = self.two_cases()
        lines.insert(positions[0], lines[positions[0]])
        self.assert_only_fails(lines, "player", "repeated chunk 1", "library_empty")

    def test_corrupt_chunk(self):
        lines, positions = self.two_cases()
        head, data = lines[positions[1]].split("data=")
        lines[positions[1]] = f"{head}data={'B' if data[0] == 'A' else 'A'}{data[1:]}"
        self.assert_only_fails(lines, "player", "digest mismatch", "library_empty")

    def test_non_base64_chunk(self):
        lines, positions = self.two_cases()
        lines[positions[1]] = lines[positions[1]][:-3] + "***"
        self.assert_only_fails(lines, "player", "corrupt base64", "library_empty")

    def test_wrong_raster_digest(self):
        self.fail_cases(["library_empty", "player"])
        (self.goldens / "player.sha256.txt").write_text(f"player={'0' * 64}\n")
        lines = self.print_log().stdout.splitlines()
        self.assert_only_fails(lines, "player", "raster digest mismatch", "library_empty")

    def test_missing_png_is_reported_and_others_printed(self):
        self.fail_cases(["library_empty", "player"])
        (self.goldens / "player.png").unlink()
        printed = self.print_log()
        self.assertEqual(1, printed.returncode)
        self.assertIn("GOLDEN_PNG_INCOMPLETE", printed.stdout)
        self.assert_only_fails(printed.stdout.splitlines(), "player", "missing_png", "library_empty")

    def test_total_over_budget_lists_emitted_and_not_emitted(self):
        self.fail_cases(NAMES[:6])
        printed = self.print_log(GOLDEN_PNG_LOG_BUDGET="40000")
        self.assertEqual(1, printed.returncode)
        summary = next(line for line in printed.stdout.splitlines() if line.startswith("GOLDEN_PNG_SUMMARY"))
        emitted, omitted = (part.split("=")[1].split(",") for part in summary.split()[1:])
        self.assertEqual(list(NAMES[:6]), emitted + omitted)
        self.assertEqual(2, len(emitted))
        self.assertIn(f"-f golden_png_cases={','.join(omitted)}", printed.stdout)
        extracted = self.extract(printed.stdout.splitlines())
        self.assertEqual(1, extracted.returncode)
        self.assertIn("over_budget", extracted.stderr)
        self.assertEqual(set(emitted), set(self.written()))

        # The documented second run collects exactly the rest.
        rest = self.print_log(GOLDEN_PNG_LOG_BUDGET="80000", GOLDEN_PNG_CASES=",".join(omitted))
        self.assertEqual(0, rest.returncode, rest.stdout)
        self.assertEqual(0, self.extract(rest.stdout.splitlines()).returncode)
        self.assertEqual(set(NAMES[:6]), set(self.written()))

    def test_oversized_png_is_not_printed(self):
        self.fail_cases(["player"])
        (self.goldens / "player.png").write_bytes(b"\x89PNG\r\n\x1a\n" + bytes(512 * 1024))
        printed = self.print_log()
        self.assertEqual(1, printed.returncode)
        self.assertIn("status=too_large", printed.stdout)
        self.assertNotIn("GOLDEN_PNG_CHUNK", printed.stdout)

    def test_subset_by_name_and_index_range(self):
        self.fail_cases(NAMES[:12])
        for spec, args, env in (
            ("names", ["--cases", f"{NAMES[0]},{NAMES[7]}"], {}),
            ("range", [], {"GOLDEN_PNG_CASES": "1,8"}),
        ):
            with self.subTest(spec):
                printed = self.print_log(*args, **env)
                self.assertEqual(0, printed.returncode, printed.stdout)
                self.assertEqual(0, self.extract(printed.stdout.splitlines()).returncode)
                self.assertEqual({NAMES[0], NAMES[7]}, set(self.written()))
        printed = self.print_log("--cases", "11-20")
        self.assertIn(f"emitted={NAMES[10]},{NAMES[11]} ", printed.stdout)

    def test_bad_subset_is_refused(self):
        self.fail_cases(["player"])
        for spec in ("0", "21", "5-3", "../secret", "nope", ","):
            with self.subTest(spec):
                printed = self.print_log("--cases", spec)
                self.assertEqual(2, printed.returncode)
                self.assertNotIn("GOLDEN_PNG_CHUNK", printed.stdout)

    def test_non_fixture_name_is_never_printed(self):
        self.fail_cases(["player", "private_library"])
        printed = self.print_log()
        self.assertEqual(1, printed.returncode)
        self.assertIn("GOLDEN_PNG_REFUSED count=1", printed.stdout)
        self.assertNotIn("private_library", printed.stdout)
        self.assertEqual(1, self.extract(printed.stdout.splitlines()).returncode)
        self.assertEqual({"player"}, set(self.written()))

    def test_non_fixture_name_is_never_written(self):
        self.fail_cases(["player"])
        lines = self.print_log().stdout.splitlines()
        for bad in ("private_library", "../escape"):
            with self.subTest(bad):
                result = self.extract([line.replace("name=player", f"name={bad}") for line in lines])
                self.assertEqual(1, result.returncode)
                self.assertIn("not a golden fixture", result.stderr)
                self.assertEqual({}, self.written())
                self.assertFalse((self.tmp / "escape.png").exists())

    def test_symlinked_or_non_png_file_is_never_printed(self):
        self.fail_cases(["library_empty", "player"])
        secret = self.tmp / "secret"
        secret.write_bytes(make_png("secret")[0])
        (self.goldens / "player.png").unlink()
        (self.goldens / "player.png").symlink_to(secret)
        (self.goldens / "library_empty.png").write_bytes(b"not an image")
        printed = self.print_log()
        self.assertEqual(1, printed.returncode)
        self.assertNotIn("GOLDEN_PNG_CHUNK", printed.stdout)

    def test_truncated_manifest(self):
        lines, _ = self.two_cases()
        del lines[1]
        result = self.extract(lines)
        self.assertEqual(1, result.returncode)
        self.assertIn("manifest is truncated", result.stderr)

    def test_log_without_manifest_fails(self):
        self.assertEqual(1, self.extract(["unrelated"]).returncode)

    def test_smoke_workflow_export_cannot_mask_the_golden_failure(self):
        workflow = WORKFLOW.read_text()
        self.assertIn(
            "python3 scripts/print_changed_golden_pngs.py app/build/outputs/androidTest-results "
            "app/build/reports/androidGoldens || true; status=$golden_status; fi;",
            workflow,
        )
        self.assertIn("GOLDEN_PNG_CASES: ${{ inputs.golden_png_cases }}", workflow)


if __name__ == "__main__":
    unittest.main()
