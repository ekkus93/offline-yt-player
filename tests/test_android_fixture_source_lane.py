"""Exercise the fixture-source lane without an emulator, Gradle or an Android build."""

import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
WORKFLOWS = REPO / ".github/workflows"
WORKFLOW = WORKFLOWS / "android-fixture-source.yml"
DRIVER = REPO / "scripts/run_fixture_source_android_test.sh"
GUARD_CHECK = REPO / "scripts/assert_release_guard_rejects_fixture_libraries.sh"
CHECKER = REPO / "scripts/assert_android_smoke_execution.py"
GRADLE = REPO / "app/build.gradle.kts"
TEST_SOURCES = REPO / "app/src/androidTest/java/com/ekkus/offlineytplayer/ui"
UI = "com.ekkus.offlineytplayer.ui"
# The lane's classes, in the order it runs them, with their method counts.
CLASSES = {
    "LibraryAddAudioLanguageFixtureSourceInstrumentedTest": 4,
    "LibraryAudioReplacementFlowFixtureSourceInstrumentedTest": 1,
    "LibraryAddSubtitlesFixtureSourceInstrumentedTest": 2,
    "ChooseAgainFixtureSourceInstrumentedTest": 2,
    "AddRefusedLinkFixtureSourceInstrumentedTest": 3,
}
GUARD_TASK = "verifyReleaseRustLibrariesHaveNoFixtureSources"


def test_methods(name: str) -> list[str]:
    source = (TEST_SOURCES / f"{name}.kt").read_text(encoding="utf-8")
    return re.findall(r"@Test\s+fun (\w+)\(", source)


def run_script(script: Path, gradlew: str, runner: str = ""):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        scripts = root / "scripts"
        scripts.mkdir()
        shutil.copy2(script, scripts / script.name)
        shutil.copy2(CHECKER, scripts / CHECKER.name)
        (scripts / "summarize_android_test_failures.py").write_text("print('summary')\n")
        (scripts / "run_instrumentation_class.py").write_text(runner)
        (root / "gradlew").write_text("#!/bin/sh\n" + gradlew)
        (root / "gradlew").chmod(0o755)
        return subprocess.run(
            ["sh", f"scripts/{script.name}"], cwd=root, capture_output=True, text=True, check=False
        )


def fake_runner(outcomes: dict[str, dict[str, str]], failing: str | None = None) -> str:
    return f"""
import pathlib, sys
import xml.etree.ElementTree as ET
assert len(sys.argv) == 3 and sys.argv[1] == '--class', sys.argv
test_class = sys.argv[2]
name = test_class.removeprefix({UI + "."!r})
with pathlib.Path('class-calls.log').open('a') as out:
    out.write(name + '\\n')
suite = ET.Element('testsuite')
for method, outcome in {outcomes!r}[name].items():
    case = ET.SubElement(suite, 'testcase', classname=test_class, name=method)
    if outcome != 'passed':
        ET.SubElement(case, outcome)
root = pathlib.Path('app/build/outputs/androidTest-results/connected')
root.mkdir(parents=True, exist_ok=True)
assert not list(root.iterdir()), 'the previous class left its report behind'
ET.ElementTree(suite).write(root / 'TEST-mock.xml', encoding='unicode')
sys.exit(1 if name == {failing!r} else 0)
"""


class FixtureSourceDriverTests(unittest.TestCase):
    def setUp(self):
        self.passing = {name: {method: "passed" for method in test_methods(name)} for name in CLASSES}
        self.assertEqual(CLASSES, {name: len(methods) for name, methods in self.passing.items()})

    def run_driver(self, outcomes, failing=None):
        return run_script(DRIVER, "exit 0\n", fake_runner(outcomes, failing))

    def with_methods(self, name, methods):
        return self.passing | {name: methods}

    def test_the_driver_requires_exactly_the_methods_of_each_class(self):
        text = DRIVER.read_text()
        for name in CLASSES:
            with self.subTest(name):
                named = re.search(rf'{name}\) methods="([^"]*)"', text).group(1).split()
                self.assertEqual(sorted(test_methods(name)), sorted(named))

    def test_all_methods_passing_passes(self):
        result = self.run_driver(self.passing)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        for name, count in CLASSES.items():
            self.assertIn(f"{UI}.{name} passed={count} skipped=0 failed=0 missing=0", result.stdout)

    def test_a_default_core_where_every_method_skips_fails_and_every_class_still_runs(self):
        result = self.run_driver(
            {name: {method: "skipped" for method in methods} for name, methods in self.passing.items()}
        )
        self.assertNotEqual(0, result.returncode)
        for name, count in CLASSES.items():
            self.assertIn(f"{UI}.{name} passed=0 skipped={count} failed=0 missing=0", result.stdout)

    def test_any_one_skipped_method_fails(self):
        for name, methods in self.passing.items():
            for method in methods:
                with self.subTest(method=method):
                    result = self.run_driver(self.with_methods(name, methods | {method: "skipped"}))
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn(f"ANDROID_SMOKE_NOT_PASSED {UI}.{name}#{method}", result.stdout)

    def test_a_missing_method_fails(self):
        for name, methods in self.passing.items():
            with self.subTest(name):
                result = self.run_driver(self.with_methods(name, dict(list(methods.items())[1:])))
                self.assertNotEqual(0, result.returncode)
                self.assertIn(f"passed={len(methods) - 1} skipped=0 failed=0 missing=1", result.stdout)

    def test_a_new_method_that_skips_fails(self):
        for name, methods in self.passing.items():
            with self.subTest(name):
                result = self.run_driver(self.with_methods(name, methods | {"aNewMethod": "skipped"}))
                self.assertNotEqual(0, result.returncode)
                self.assertIn(f"ANDROID_SMOKE_NOT_PASSED {UI}.{name}#aNewMethod", result.stdout)

    def test_a_failed_instrumentation_run_fails_even_if_the_named_methods_passed(self):
        for name in CLASSES:
            with self.subTest(name):
                self.assertNotEqual(0, self.run_driver(self.passing, failing=name).returncode)


class ReleaseGuardCheckTests(unittest.TestCase):
    def test_passes_only_when_the_guard_rejects_the_library_for_that_reason(self):
        rejected = run_script(
            GUARD_CHECK, "echo 'x.so was built with the fixture-sources feature; rebuild it'; exit 1\n"
        )
        self.assertEqual(0, rejected.returncode, rejected.stdout + rejected.stderr)
        self.assertIn("RELEASE_FIXTURE_GUARD_OK", rejected.stdout)

        accepted = run_script(GUARD_CHECK, "exit 0\n")
        self.assertNotEqual(0, accepted.returncode)
        self.assertIn("RELEASE_FIXTURE_GUARD_ACCEPTED_A_FIXTURE_LIBRARY", accepted.stdout)

        broken = run_script(GUARD_CHECK, "echo 'Missing Rust Android native library'; exit 1\n")
        self.assertNotEqual(0, broken.returncode)
        self.assertIn("RELEASE_FIXTURE_GUARD_FAILED_FOR_ANOTHER_REASON", broken.stdout)

    def test_release_packaging_depends_on_the_guard_and_its_marker_is_the_source_id(self):
        gradle = GRADLE.read_text(encoding="utf-8")
        self.assertRegex(
            gradle,
            r'it\.name == "mergeReleaseJniLibFolders" \}\.configureEach \{\s+dependsOn\(' + GUARD_TASK,
        )
        source = (REPO / "core/src/fixture_dubbed_source.rs").read_text(encoding="utf-8")
        marker = re.search(r'val marker = "([^"]+)"', gradle).group(1)
        self.assertIn(f'FIXTURE_SOURCE_ID: &str = "{marker}"', source)


class FixtureSourceWorkflowTests(unittest.TestCase):
    def test_both_packaged_abis_are_built_with_the_feature_and_the_checks_run(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        for target in ("aarch64-linux-android", "x86_64-linux-android"):
            self.assertIn(
                f"cargo build -p offline-yt-core --features fixture-sources --target {target}", workflow
            )
        self.assertIn('test "$(git rev-parse HEAD)" = "$GITHUB_SHA"', workflow)
        self.assertIn("run: sh scripts/assert_release_guard_rejects_fixture_libraries.sh", workflow)
        self.assertIn("script: sh scripts/run_fixture_source_android_test.sh", workflow)
        # Nothing this lane builds may be saved where another job would restore it.
        self.assertNotIn("uses: actions/cache@", workflow)

    def test_no_other_workflow_builds_with_the_feature(self):
        for path in sorted(WORKFLOWS.glob("*.yml")):
            if path != WORKFLOW:
                with self.subTest(workflow=path.name):
                    text = path.read_text(encoding="utf-8")
                    self.assertNotRegex(text, r"--features[ =]\S*fixture-sources")


if __name__ == "__main__":
    unittest.main()
