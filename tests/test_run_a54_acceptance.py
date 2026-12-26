"""Exercise the device acceptance script with fake adb, Gradle, aapt2 and instrumentation runner."""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
SCRIPT = REPO / "scripts/run_a54_acceptance.sh"
ASSERT = REPO / "scripts/assert_android_smoke_execution.py"
UI = REPO / "app/src/androidTest/java/com/ekkus/offlineytplayer/ui"
PREFIX = "com.ekkus.offlineytplayer.ui."
DEFAULT_CLASSES = (
    "DiagnosticsPageInstrumentedTest",
    "LibraryAudioLanguagesRealLibraryInstrumentedTest",
    "LibrarySubtitlesRealLibraryInstrumentedTest",
)
FIXTURE_CLASSES = (
    "LibraryAddAudioLanguageFixtureSourceInstrumentedTest",
    "LibraryAddSubtitlesFixtureSourceInstrumentedTest",
)

FAKE_ADB = """#!/bin/sh
echo "$*" >> "$FAKE_CALLS"
[ "$1" = "-s" ] && shift 2
case "$*" in
    get-state) echo device ;;
    "shell getprop"*) echo fake ;;
    "shell dumpsys power") echo "  mWakefulness=Awake" ;;
esac
"""

# Reports every required method of the requested class, skipping $FAKE_SKIP.
FAKE_RUNNER = """
import os, sys
from pathlib import Path
klass = sys.argv[sys.argv.index("--class") + 1]
name = klass.rsplit(".", 1)[1]
source = Path(os.environ["FAKE_SOURCES"]) / f"{name}.kt"
import re
methods = re.findall(r"@Test\\s+(?:public\\s+)?fun (\\w+)", source.read_text())
cases = "".join(
    f'<testcase classname="{klass}" name="{m}">' + ("<skipped/>" if m == os.environ.get("FAKE_SKIP") else "") + "</testcase>"
    for m in methods
)
results = Path("app/build/outputs/androidTest-results/connected")
results.mkdir(parents=True, exist_ok=True)
(results / "TEST-fake.xml").write_text(f"<testsuites><testsuite>{cases}</testsuite></testsuites>")
with open(os.environ["FAKE_CALLS"], "a") as calls:
    calls.write(f"runner {klass} suffix={os.environ.get('OYP_APPLICATION_ID_SUFFIX')}\\n")
"""


def source_methods(name):
    return re.findall(r"@Test\s+(?:public\s+)?fun (\w+)", (UI / f"{name}.kt").read_text())


class A54AcceptanceTests(unittest.TestCase):
    def run_script(self, *args, serial="emulator-5570", core="default", package="com.ekkus.offlineytplayer.bench",
                   skip="", dirty=None):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "repo"
            (root / "scripts").mkdir(parents=True)
            shutil.copy2(SCRIPT, root / "scripts" / SCRIPT.name)
            shutil.copy2(ASSERT, root / "scripts" / ASSERT.name)
            (root / "scripts/run_instrumentation_class.py").write_text(FAKE_RUNNER)
            for apk in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
                path = root / "app/build/outputs/apk" / apk
                path.parent.mkdir(parents=True, exist_ok=True)
                marker = b"oyp-fixture-dubbed-source" if core == "fixture" else b"plain"
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr("lib/x86_64/liboffline_yt_core.so", marker)
            # git reports a clean tree at a descendant unless a test dirties it.
            bin_dir = Path(tmp) / "bin"
            bin_dir.mkdir()
            tools = {
                "git": '#!/bin/sh\ncase "$1" in status) printf "%s" "$FAKE_DIRTY" ;; rev-parse) echo 0123abc ;; esac\n',
                "adb": FAKE_ADB,
                "aapt2": '#!/bin/sh\ncase "$3" in *androidTest*) echo "$FAKE_PACKAGE.test" ;; *) echo "$FAKE_PACKAGE" ;; esac\n',
            }
            for tool, text in tools.items():
                (bin_dir / tool).write_text(text)
                (bin_dir / tool).chmod(0o755)
            calls = Path(tmp) / "calls.log"
            env = {k: v for k, v in os.environ.items() if k != "ANDROID_SERIAL"}
            env.update(
                PATH=f"{bin_dir}{os.pathsep}{env['PATH']}", ADB=str(bin_dir / "adb"), AAPT2=str(bin_dir / "aapt2"),
                FAKE_CALLS=str(calls), FAKE_PACKAGE=package, FAKE_SOURCES=str(UI), FAKE_SKIP=skip,
                FAKE_DIRTY=dirty or "",
            )
            if serial:
                env["ANDROID_SERIAL"] = serial
            result = subprocess.run(
                ["sh", "scripts/run_a54_acceptance.sh", "--no-build", *args],
                cwd=root, env=env, capture_output=True, text=True, check=False,
            )
            evidence = [p.read_text() for p in root.glob("tmp/a54-acceptance/*/evidence.txt")]
            return result, calls.read_text() if calls.exists() else "", evidence[0] if evidence else ""

    def runner_classes(self, calls):
        return [line.split()[1] for line in calls.splitlines() if line.startswith("runner ")]

    def test_refuses_without_a_serial(self):
        result, calls, _ = self.run_script(serial=None)
        self.assertEqual(2, result.returncode)
        self.assertEqual("", calls)

    def test_refuses_unknown_arguments(self):
        result, calls, _ = self.run_script("--wipe")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", calls)

    def test_refuses_a_dirty_tree_before_touching_the_device(self):
        result, calls, _ = self.run_script(dirty=" M app/build.gradle.kts")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", calls)

    def test_default_run_requires_the_ordinary_classes_under_the_bench_id(self):
        result, calls, evidence = self.run_script()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual([PREFIX + name for name in DEFAULT_CLASSES], self.runner_classes(calls))
        self.assertEqual(3, calls.count("suffix=.bench"))
        self.assertIn("git_head=0123abc", evidence)
        self.assertIn("A54_ACCEPTANCE_OK core=default", evidence)
        self.assertNotIn("settings", calls)

    def test_fixture_run_requires_the_fixture_classes(self):
        result, calls, _ = self.run_script("--fixture-core", core="fixture")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual([PREFIX + name for name in FIXTURE_CLASSES], self.runner_classes(calls))

    def test_required_method_lists_match_the_test_sources(self):
        script = SCRIPT.read_text()
        for name in DEFAULT_CLASSES + FIXTURE_CLASSES:
            block = re.search(rf'{name}\) echo "(.*?)" ;;', script, re.DOTALL)
            self.assertIsNotNone(block, name)
            self.assertEqual(source_methods(name), block.group(1).split(), name)

    def test_a_skipped_method_fails_the_run(self):
        skipped = source_methods(FIXTURE_CLASSES[0])[0]
        result, _, evidence = self.run_script("--fixture-core", core="fixture", skip=skipped)
        self.assertEqual(1, result.returncode)
        self.assertIn(f"ANDROID_SMOKE_METHOD skipped {PREFIX}{FIXTURE_CLASSES[0]}#{skipped}", evidence)
        self.assertIn("A54_ACCEPTANCE_FAILED", evidence)

    def test_the_apk_core_must_match_the_flag(self):
        for args, core in ((("--fixture-core",), "default"), ((), "fixture")):
            result, calls, evidence = self.run_script(*args, core=core)
            self.assertEqual(1, result.returncode)
            self.assertEqual([], self.runner_classes(calls))
            self.assertIn("A54_ACCEPTANCE_WRONG_CORE", evidence)

    def test_refuses_apks_that_would_replace_the_personal_app(self):
        result, calls, evidence = self.run_script(package="com.ekkus.offlineytplayer")
        self.assertEqual(1, result.returncode)
        self.assertEqual([], self.runner_classes(calls))
        self.assertIn("A54_ACCEPTANCE_WRONG_PACKAGE", evidence)


if __name__ == "__main__":
    unittest.main()
