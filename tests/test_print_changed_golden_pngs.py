import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PRINT = ROOT / "scripts" / "print_changed_golden_pngs.py"
EXTRACT = ROOT / "scripts" / "extract_golden_pngs_from_log.py"
WORKFLOW = ROOT / ".github" / "workflows" / "android-smoke.yml"

FAILURE_XML = """<testsuites><testsuite><testcase name="golden_add_invalid">
<failure>java.lang.AssertionError: Golden 'add_invalid' changed. Review the PNG artifact. actual=abc</failure>
</testcase></testsuite></testsuites>"""


def run(*args):
    return subprocess.run([sys.executable, *map(str, args)], capture_output=True, text=True)


class PrintChangedGoldenPngsTest(unittest.TestCase):
    def test_round_trip_through_timestamped_log(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            results = tmp / "results" / "connected"
            results.mkdir(parents=True)
            (results / "TEST-device.xml").write_text(FAILURE_XML)
            goldens = tmp / "goldens"
            goldens.mkdir()
            png = bytes(range(256)) * 40
            (goldens / "add_invalid.png").write_bytes(png)
            (goldens / "library_empty.png").write_bytes(b"unchanged")

            printed = run(PRINT, tmp / "results", goldens)
            self.assertEqual(0, printed.returncode, printed.stderr)
            self.assertIn("GOLDEN_PNG_BEGIN name=add_invalid", printed.stdout)
            self.assertNotIn("library_empty", printed.stdout)

            log = tmp / "job.log"
            log.write_text("".join(f"2026-12-14T10:00:00.0000000Z {line}\n" for line in printed.stdout.splitlines()))
            extracted = run(EXTRACT, log, tmp / "out")
            self.assertEqual(0, extracted.returncode, extracted.stderr)
            self.assertEqual(png, (tmp / "out" / "add_invalid.png").read_bytes())

    def test_no_failures_prints_nothing_to_decode(self):
        with tempfile.TemporaryDirectory() as tmp:
            printed = run(PRINT, Path(tmp) / "missing", Path(tmp))
            self.assertEqual(0, printed.returncode)
            self.assertIn("GOLDEN_PNG_NONE", printed.stdout)

    def test_corrupt_log_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "job.log"
            log.write_text(
                "GOLDEN_PNG_BEGIN name=add_invalid bytes=4 file_sha256=" + "0" * 64 + "\n"
                "GOLDEN_PNG_DATA AAAAAA==\nGOLDEN_PNG_END name=add_invalid\n"
            )
            self.assertEqual(1, run(EXTRACT, log, Path(tmp) / "out").returncode)

    def test_smoke_workflow_prints_changed_goldens_on_failure(self):
        workflow = WORKFLOW.read_text()
        self.assertIn(
            "python3 scripts/print_changed_golden_pngs.py app/build/outputs/androidTest-results app/build/reports/androidGoldens || true",
            workflow,
        )


if __name__ == "__main__":
    unittest.main()
