"""Guard all named Compose PNG/raster hash evidence pairs."""
import contextlib
import io
import re
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from scripts import assert_android_smoke_execution
from scripts.verify_android_golden_exports import NAMES, PNG_SIGNATURE, verify

ROOT = Path(__file__).resolve().parents[1]
GOLDEN_CLASS = "com.ekkus.offlineytplayer.ui.ProductionComposeGoldenTest"
AUDIO_CASES = {
    "add_audio_summary": "golden_add_audio_summary",
    "add_audio_languages_short": "golden_add_audio_languages_short",
    "add_audio_languages_long": "golden_add_audio_languages_long",
    "player_audio_languages": "golden_player_audio_languages",
}


class GoldenEvidenceVerifierTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.directory = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)
        for index, name in enumerate(NAMES):
            (self.directory / f"{name}.png").write_bytes(PNG_SIGNATURE + b"sample-image")
            (self.directory / f"{name}.sha256").write_text(f"{name}={index:064x}\n")

    def run_verifier(self):
        with contextlib.redirect_stderr(io.StringIO()):
            return verify(self.directory)

    def test_complete_bundle_passes_and_writes_manifest(self):
        self.assertEqual(0, self.run_verifier())
        content = (self.directory / "golden-raster-sha256.txt").read_text()
        self.assertEqual(len(NAMES), len(content.splitlines()))

    def test_media_store_text_mime_extension_passes(self):
        for name in NAMES:
            (self.directory / f"{name}.sha256").rename(
                self.directory / f"{name}.sha256.txt"
            )
        self.assertEqual(0, self.run_verifier())
        content = (self.directory / "golden-raster-sha256.txt").read_text()
        self.assertEqual(len(NAMES), len(content.splitlines()))

    def test_missing_png_fails(self):
        (self.directory / f"{NAMES[0]}.png").unlink()
        self.assertEqual(1, self.run_verifier())

    def test_missing_sidecar_fails(self):
        (self.directory / f"{NAMES[0]}.sha256").unlink()
        self.assertEqual(1, self.run_verifier())

    def test_malformed_sidecar_fails(self):
        (self.directory / f"{NAMES[0]}.sha256").write_text("wrong=" + "a" * 64)
        self.assertEqual(1, self.run_verifier())

    def test_requires_24_distinct_named_cases(self):
        self.assertEqual(24, len(set(NAMES)))
        self.assertEqual(24, len(NAMES))
        self.assertLessEqual(set(AUDIO_CASES), set(NAMES))

    def test_each_missing_audio_language_export_fails(self):
        for name in AUDIO_CASES:
            for suffix in ("png", "sha256"):
                with self.subTest(name=name, suffix=suffix):
                    path = self.directory / f"{name}.{suffix}"
                    content = path.read_bytes()
                    path.unlink()
                    self.assertEqual(1, self.run_verifier())
                    path.write_bytes(content)
        self.assertEqual(0, self.run_verifier())

    def test_repeated_digest_fails(self):
        first = (self.directory / f"{NAMES[0]}.sha256").read_text().split("=")[1]
        for name in AUDIO_CASES:
            with self.subTest(name=name):
                path = self.directory / f"{name}.sha256"
                content = path.read_text()
                path.write_text(f"{name}={first}")
                self.assertEqual(1, self.run_verifier())
                path.write_text(content)

    def test_truncated_png_fails(self):
        (self.directory / f"{NAMES[0]}.png").write_bytes(b"not a PNG")
        self.assertEqual(1, self.run_verifier())


class GoldenNamedExecutionTest(unittest.TestCase):
    """The smoke workflow requires every golden method, so a case cannot silently not run."""

    def setUp(self):
        workflow = (ROOT / ".github" / "workflows" / "android-smoke.yml").read_text()
        self.required = re.findall(rf"--required-test {re.escape(GOLDEN_CLASS)}#(\w+)", workflow)

    def guard(self, cases):
        with tempfile.TemporaryDirectory() as tmp:
            body = "".join(
                f'<testcase classname="{GOLDEN_CLASS}" name="{method}">{child}</testcase>'
                for method, child in cases.items()
            )
            Path(tmp, "TEST-goldens.xml").write_text(f"<testsuite>{body}</testsuite>")
            argv = ["guard", "--results-dir", tmp, "--required-class", GOLDEN_CLASS]
            for method in self.required:
                argv += ["--required-test", f"{GOLDEN_CLASS}#{method}"]
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
                return assert_android_smoke_execution.main()

    def test_workflow_requires_every_golden_method_in_the_source(self):
        source = (ROOT / "app/src/androidTest/java/com/ekkus/offlineytplayer/ui/ProductionComposeGoldenTest.kt").read_text()
        declared = re.findall(r"@Test\s+fun (golden_\w+)", source)
        self.assertEqual(sorted(declared), sorted(self.required))
        self.assertEqual(len(NAMES), len(self.required))
        self.assertLessEqual(set(AUDIO_CASES.values()), set(self.required))

    def test_missing_or_skipped_audio_language_case_fails(self):
        complete = {method: "" for method in self.required}
        self.assertEqual(0, self.guard(complete))
        for method in AUDIO_CASES.values():
            with self.subTest(method=method, state="missing"):
                self.assertEqual(1, self.guard({k: v for k, v in complete.items() if k != method}))
            with self.subTest(method=method, state="skipped"):
                self.assertEqual(1, self.guard({**complete, method: "<skipped/>"}))


if __name__ == "__main__":
    unittest.main()
