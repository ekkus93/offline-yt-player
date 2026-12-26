"""The device-independent parts of the first-frame measurement and its seeding."""

import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
SCRIPT = REPO / "scripts/measure_first_frame.py"
sys.path.insert(0, str(REPO / "scripts"))
import measure_first_frame as measure  # noqa: E402
import seed_fixture_library as seeding  # noqa: E402

COLD = """Starting: Intent { cmp=a/b }
Status: ok
LaunchState: COLD
Activity: a/b
TotalTime: 512
WaitTime: 520
Complete
"""

FRAMES = """Stats since: 1ns
---PROFILEDATA---
Flags,IntendedVsync,Vsync,FrameCompleted,
0,1000000,1000000,9000000,
1,20000000,20000000,520000000,
0,30000000,30000000,0,
---PROFILEDATA---
"""


class ParsingTests(unittest.TestCase):
    def test_reads_a_cold_start(self):
        self.assertEqual({"total_ms": 512, "wait_ms": 520}, measure.parse_am_start(COLD))

    def test_refuses_a_warm_start(self):
        with self.assertRaises(ValueError):
            measure.parse_am_start(COLD.replace("COLD", "WARM"))

    def test_frame_durations_ignore_unfinished_frames(self):
        self.assertEqual([8.0, 500.0], measure.frame_durations(FRAMES))

    def test_summary_has_median_and_spread(self):
        summary = measure.summarize([1.0, 2.0, 3.0, 4.0, 100.0])
        self.assertEqual((3.0, 1.0, 100.0, 2.0), (summary["median"], summary["min"], summary["max"], summary["iqr"]))

    def test_finds_a_button_by_description_or_text(self):
        dump = (
            "<?xml version='1.0'?><hierarchy><node text='' content-desc='Continue Video number 1' "
            "bounds='[0,100][200,300]'/></hierarchy>UI hierchary dumped to: /dev/tty"
        )
        self.assertEqual((100, 200), measure.find_center(dump, "Continue"))
        self.assertIsNone(measure.find_center(dump, "Pause"))


class RefusalTests(unittest.TestCase):
    def run_script(self, *args, badging="package: name='com.ekkus.offlineytplayer'\n"):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "release.apk").write_bytes(b"apk")
            aapt2 = root / "aapt2"
            aapt2.write_text(f"#!/bin/sh\ncat <<'END'\n{badging}END\n")
            aapt2.chmod(0o755)
            adb = root / "adb"
            adb.write_text("#!/bin/sh\necho called >> adb.log\n")
            adb.chmod(0o755)
            env = {k: v for k, v in os.environ.items() if k != "ANDROID_SERIAL"}
            env.update(AAPT2=str(aapt2), ADB=str(adb))
            result = subprocess.run(
                [sys.executable, str(SCRIPT), "--apk", "release.apk", "--git-sha", "abc", "--out", "out.json", *args],
                cwd=root, env=env, capture_output=True, text=True, check=False,
            )
            return result, (root / "adb.log").exists()

    def test_requires_a_serial(self):
        result, touched = self.run_script("--metric", "launch")
        self.assertEqual(2, result.returncode)
        self.assertFalse(touched)

    def test_player_metric_needs_a_seed_apk(self):
        result, _ = self.run_script("--serial", "s", "--metric", "player")
        self.assertEqual(2, result.returncode)

    def test_never_touches_the_personal_package(self):
        result, touched = self.run_script("--serial", "s", "--metric", "launch")
        self.assertEqual(1, result.returncode)
        self.assertIn("not a .bench package", result.stderr)
        self.assertFalse(touched)

    def test_refuses_a_debuggable_apk(self):
        badging = "package: name='com.ekkus.offlineytplayer.bench'\napplication-debuggable\n"
        result, touched = self.run_script("--serial", "s", "--metric", "launch", badging=badging)
        self.assertIn("debuggable", result.stderr)
        self.assertFalse(touched)

    def test_seeding_refuses_the_personal_package(self):
        result = subprocess.run(
            [sys.executable, str(REPO / "scripts/seed_fixture_library.py"), "--serial", "s",
             "--package", "com.ekkus.offlineytplayer"],
            capture_output=True, text=True, check=False,
        )
        self.assertEqual(2, result.returncode)


class SeedingTests(unittest.TestCase):
    def test_adds_videos_whose_files_exist_and_resumes_the_first(self):
        with tempfile.TemporaryDirectory() as tmp:
            database = Path(tmp) / "library.sqlite3"
            connection = sqlite3.connect(database)
            connection.executescript(
                "CREATE TABLE library_items(item_id TEXT PRIMARY KEY, provider, source_media_id, canonical_url, "
                "display_title, duration_ms, quality_label, created_at_epoch_ms, playback_position_ms, completed);"
                "CREATE TABLE assets(item_id, asset_id, kind_json, relative_path, bytes, sha256, mime_type, "
                "PRIMARY KEY(item_id, asset_id));"
            )
            connection.close()
            seeding.add_items(database, 3)
            connection = sqlite3.connect(database)
            self.assertEqual(
                [("Video number 1", 5000), ("Video number 2", 0), ("Video number 3", 0)],
                connection.execute("SELECT display_title, playback_position_ms FROM library_items ORDER BY item_id").fetchall(),
            )
            self.assertEqual(6, connection.execute("SELECT COUNT(*) FROM assets WHERE bytes > 0").fetchone()[0])
            connection.close()


if __name__ == "__main__":
    unittest.main()
