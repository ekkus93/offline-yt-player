"""Tests for scripts/golden_pixel_diff.py."""

import base64
import hashlib
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))

import golden_pixel_diff as tool  # noqa: E402

GREY = bytes((100, 100, 100, 255))


def log_block(name, data, digest=None):
    return "\n".join(
        [
            f"job\tstep\t2026 GOLDEN_PNG_BEGIN name={name} bytes={len(data)} "
            f"file_sha256={digest or hashlib.sha256(data).hexdigest()}",
            f"job\tstep\t2026 GOLDEN_PNG_DATA {base64.b64encode(data).decode()}",
            f"job\tstep\t2026 GOLDEN_PNG_END name={name}",
        ]
    )


class GoldenPixelDiffTest(unittest.TestCase):
    def test_reports_each_changed_pixel_and_marks_it(self):
        expected = tool.encode(2, 2, GREY * 4)
        actual = tool.encode(2, 2, GREY * 3 + bytes((100, 101, 100, 255)))

        changed, largest, marked = tool.compare(expected, actual)

        self.assertEqual([(1, 1)], changed)
        self.assertEqual(1, largest)
        width, height, pixels = tool.decode(marked)
        self.assertEqual((4, 4), (width, height))
        self.assertEqual(tool.MAGENTA, pixels[-4:])
        self.assertEqual(bytes((35, 35, 35, 255)), pixels[:4])

    def test_refuses_images_of_different_sizes(self):
        with self.assertRaisesRegex(ValueError, "sizes differ"):
            tool.compare(tool.encode(1, 1, GREY), tool.encode(2, 1, GREY * 2))

    def test_rebuilds_a_block_that_matches_its_digest(self):
        png = tool.encode(1, 1, GREY)

        images, errors = tool.rebuild_v1(log_block("player", png))

        self.assertEqual(({"player": png}, []), (images, errors))

    def test_rejects_a_wrong_digest_and_an_unknown_name(self):
        png = tool.encode(1, 1, GREY)

        for block in (log_block("player", png, "0" * 64), log_block("../escape", png)):
            images, errors = tool.rebuild_v1(block)
            self.assertEqual({}, images)
            self.assertIn("no image was rebuilt", errors)
            self.assertEqual(2, len(errors))


if __name__ == "__main__":
    unittest.main()
