"""Exercise scripts/owner_check.py without a device, an SDK or a build.

The script runs against a phone that holds a real Library, so these tests pin what it may
touch: only the separate test copy.
"""

import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

REPO = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO / "scripts"))

import owner_check  # noqa: E402

GRADLE = (REPO / "app/build.gradle.kts").read_text(encoding="utf-8")


class Recorder:
    def __init__(self, package: str = owner_check.PACKAGE, fail: str = ""):
        self.commands: list[list[str]] = []
        self.inputs: list[bytes] = []
        self.package = package
        self.fail = fail

    def __call__(self, command, **options):
        self.commands.append([str(part) for part in command])
        if "input" in options:
            self.inputs.append(options["input"])
        if self.fail and self.fail in command[0]:
            raise subprocess.CalledProcessError(1, command)
        return subprocess.CompletedProcess(command, 0, stdout=f"{self.package}\n")


def apk(directory: str, library: bytes = owner_check.FIXTURE_MARKER) -> Path:
    path = Path(directory) / "app.apk"
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("lib/arm64-v8a/liboffline_yt_core.so", library)
    return path


class OwnerCheckTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = temporary.name
        build_tools = Path(self.directory) / "build-tools/36.0.0"
        build_tools.mkdir(parents=True)
        (build_tools / "aapt2").write_text("")
        environment = mock.patch.dict(
            os.environ, {"ANDROID_SERIAL": "test-serial", "ANDROID_HOME": self.directory}
        )
        environment.start()
        self.addCleanup(environment.stop)

    def record(self, **options) -> Recorder:
        recorder = Recorder(**options)
        patcher = mock.patch.object(owner_check, "run", recorder)
        patcher.start()
        self.addCleanup(patcher.stop)
        return recorder

    def test_no_device_command_names_the_real_app_as_its_target(self):
        recorder = self.record()
        for kind in owner_check.DAMAGE:
            self.assertEqual(0, owner_check.main(["damaged", kind]))
        for kind in owner_check.REFUSALS:
            self.assertEqual(0, owner_check.main(["refused", kind]))
        self.assertEqual(0, owner_check.main(["healthy"]))
        self.assertEqual(0, owner_check.main(["remove"]))
        owner_check.install(apk(self.directory))

        for command in recorder.commands:
            if command[0].endswith("aapt2"):
                continue
            self.assertEqual(["-s", "test-serial"], command[1:3], command)
            # The real id appears only inside the test copy's own component name.
            self.assertNotIn(owner_check.REAL_PACKAGE, command, command)
            action = command[3:]
            if action[0] != "install":
                self.assertTrue(
                    any(owner_check.PACKAGE in part for part in action), command
                )
            self.assertNotIn("clear", action, command)
        uninstalls = [c[3:] for c in recorder.commands if "uninstall" in c]
        self.assertEqual([["uninstall", "com.ekkus.offlineytplayer.ownercheck"]], uninstalls)

    def test_files_are_only_changed_as_the_test_copy(self):
        recorder = self.record()
        owner_check.damaged("unreadable")
        shell = [c for c in recorder.commands if "rm -f" in c[-1] or "cat >" in c[-1]]
        self.assertEqual(2, len(shell))
        for command in shell:
            self.assertEqual(["shell", "run-as", owner_check.PACKAGE, "sh", "-c"], command[3:8])
            # Relative paths only: run-as starts in the test copy's own data directory.
            self.assertNotIn("/", command[-1].replace("files/", ""))
        self.assertTrue(recorder.inputs[0].startswith(b"This is not a database"))

    def test_the_real_app_is_never_installed_over(self):
        recorder = self.record(package=owner_check.REAL_PACKAGE)
        with self.assertRaisesRegex(owner_check.Refused, "not the test copy"):
            owner_check.install(apk(self.directory))
        self.assertEqual([], [c for c in recorder.commands if "install" in c])

    def test_an_apk_without_the_test_source_is_not_installed(self):
        recorder = self.record()
        with self.assertRaisesRegex(owner_check.Refused, "test-only source"):
            owner_check.install(apk(self.directory, b"default core"))
        self.assertEqual([], [c for c in recorder.commands if "install" in c])

    def test_a_device_command_needs_a_named_device(self):
        recorder = self.record()
        del os.environ["ANDROID_SERIAL"]
        self.assertEqual(1, owner_check.main(["remove"]))
        self.assertEqual([], recorder.commands)

    def test_each_damaged_database_is_what_its_name_says(self):
        for kind, version in (("newer", 999), ("malformed", None), ("unreadable", None)):
            path = Path(self.directory) / f"{kind}.sqlite3"
            owner_check.write_damaged_database(path, kind)
            connection = sqlite3.connect(path)
            try:
                query = "SELECT version FROM schema_meta"
                if version is None:
                    with self.assertRaises(sqlite3.DatabaseError):
                        connection.execute(query).fetchone()
                else:
                    self.assertEqual((version,), connection.execute(query).fetchone())
            finally:
                connection.close()

    def test_a_failed_build_leaves_no_fixture_library_behind(self):
        self.record(fail="gradlew")
        tools = Path(self.directory) / "ndk" / owner_check.NDK_VERSION
        (tools / "toolchains/llvm/prebuilt/linux-x86_64/bin").mkdir(parents=True)
        root = Path(self.directory) / "repo"
        libraries = [root / "target" / t / "debug/liboffline_yt_core.so" for t in owner_check.TARGETS]
        for library in libraries:
            library.parent.mkdir(parents=True)
            library.write_bytes(owner_check.FIXTURE_MARKER)
        with mock.patch.multiple(
            owner_check, REPO=root, BUILT_APK=root / "built.apk", KEPT_APK=root / "kept.apk"
        ):
            self.assertEqual(1, owner_check.main(["build"]))
        self.assertEqual([], [library for library in libraries if library.exists()])

    def test_the_links_are_the_ones_the_test_source_claims(self):
        source = (REPO / "core/src/fixture_dubbed_source.rs").read_text(encoding="utf-8")
        table = source.split("const REFUSALS")[1].split("];")[0]
        self.assertEqual(list(owner_check.REFUSALS), re.findall(r'\("([a-z-]+)", "', table))

    def test_the_variant_exists_only_on_request_and_has_its_own_application_id(self):
        self.assertIn('create("ownerCheck")', GRADLE)
        self.assertIn('applicationIdSuffix = ".ownercheck"', GRADLE)
        self.assertEqual(1, GRADLE.count("applicationIdSuffix"))
        self.assertIn('providers.gradleProperty("oypOwnerCheck").isPresent', GRADLE)
        self.assertIn(
            'beforeVariants(selector().withBuildType("ownerCheck")) { it.enable = ownerCheckRequested }',
            GRADLE,
        )


if __name__ == "__main__":
    unittest.main()
