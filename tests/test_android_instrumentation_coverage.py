"""Every Android instrumentation class is run by a workflow or is excluded here with a reason.

A text scan: a class is run when its name appears, outside comment lines, in a workflow or in a
script a workflow runs with sh, bash or python3, directly or through another script. A script that
is only mentioned, such as in an error message, is not followed. Naming a class is taken as running
it; the lanes' own checks are what prove that its tests executed.
"""

import re
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
TESTS = REPO / "app/src/androidTest/java"
WORKFLOWS = REPO / ".github/workflows"

# The only list of classes that no workflow runs, each with its reason.
EXCLUDED = {
    "AudioSwitchTimingInstrumentedTest": (
        "Timing thresholds fail when the host is busy; it is a local and phone measurement."
    ),
}


def test_classes() -> list[str]:
    names = []
    for path in sorted(TESTS.rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        if re.search(r"@Test\b", text):
            assert re.search(rf"\bclass {path.stem}\b", text), f"{path} must declare class {path.stem}"
            names.append(path.stem)
    return names


def uncommented(path: Path) -> str:
    lines = path.read_text(encoding="utf-8").splitlines()
    return "\n".join(line for line in lines if not line.lstrip().startswith("#"))


def workflow_run_text() -> str:
    """The workflows and every script they run, directly or through another script."""
    pending = sorted(WORKFLOWS.glob("*.yml"))
    seen = set(pending)
    texts = []
    while pending:
        text = uncommented(pending.pop())
        texts.append(text)
        for name in re.findall(r"\b(?:sh|bash|python3)\s+scripts/([\w.-]+\.(?:sh|py))\b", text):
            script = REPO / "scripts" / name
            if script not in seen and script.is_file():
                seen.add(script)
                pending.append(script)
    return "\n".join(texts)


def is_named(name: str, text: str) -> bool:
    return re.search(rf"\b{name}\b", text) is not None


class AndroidInstrumentationCoverageTests(unittest.TestCase):
    def test_every_instrumentation_class_is_run_by_a_workflow_or_excluded(self):
        classes = test_classes()
        self.assertTrue(classes, "no instrumentation classes found")
        run = workflow_run_text()
        uncovered = [name for name in classes if name not in EXCLUDED and not is_named(name, run)]
        self.assertEqual(
            [],
            uncovered,
            "no workflow runs these classes; add them to a lane, or to EXCLUDED with a reason",
        )

    def test_exclusions_are_current_and_explained(self):
        classes = test_classes()
        run = workflow_run_text()
        for name, reason in EXCLUDED.items():
            with self.subTest(name):
                self.assertIn(name, classes, "excluded class no longer exists")
                self.assertFalse(is_named(name, run), "excluded class is run by a workflow")
                self.assertTrue(reason.strip())


if __name__ == "__main__":
    unittest.main()
