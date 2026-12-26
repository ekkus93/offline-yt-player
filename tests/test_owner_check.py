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

    def checkout(self, fail: str = "", existing: bool = True):
        """A checkout with ordinary libraries, and a cargo and Gradle that write like the real ones."""
        tools = Path(self.directory) / "ndk" / owner_check.NDK_VERSION
        (tools / "toolchains/llvm/prebuilt/linux-x86_64/bin").mkdir(parents=True)
        root = Path(self.directory) / "repo"
        ordinary = {}
        for abi, target in zip(("arm64-v8a", "x86_64"), owner_check.TARGETS):
            for path in (
                root / "target" / target / "debug/liboffline_yt_core.so",
                root / "app/build/generated/rustJniLibs" / abi / "liboffline_yt_core.so",
            ):
                ordinary[path] = f"ordinary {target}".encode()
        if existing:
            for path, content in ordinary.items():
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
        built, kept = root / "built.apk", root / "tmp/kept.apk"
        commands: list[list[str]] = []

        def tool(command, **options):
            commands.append(list(command))
            if command[0] == "cargo":
                chosen = options["env"].get("CARGO_TARGET_DIR", "target")
                if "--target-dir" in command:
                    chosen = command[command.index("--target-dir") + 1]
                target = command[command.index("--target") + 1]
                library = root / chosen / target / "debug/liboffline_yt_core.so"
                library.parent.mkdir(parents=True, exist_ok=True)
                library.write_bytes(owner_check.FIXTURE_MARKER)
            if fail and fail in command[0]:
                raise subprocess.CalledProcessError(1, command)
            if command[0] == "./gradlew":
                root.mkdir(exist_ok=True)
                built.write_bytes(b"test copy")
            return subprocess.CompletedProcess(command, 0)

        for patcher in (
            mock.patch.object(owner_check, "run", tool),
            mock.patch.multiple(owner_check, REPO=root, BUILT_APK=built, KEPT_APK=kept),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)
        return root, ordinary, kept, commands

    def assert_unchanged(self, ordinary):
        for path, content in ordinary.items():
            self.assertTrue(path.is_file(), f"{path} was deleted")
            self.assertEqual(content, path.read_bytes(), f"{path} was overwritten")

    def test_a_build_leaves_the_ordinary_libraries_as_they_were(self):
        root, ordinary, kept, commands = self.checkout()
        self.assertEqual(0, owner_check.main(["build"]))
        self.assert_unchanged(ordinary)
        self.assertEqual(b"test copy", kept.read_bytes())
        # The test-only libraries stay in the script's own cargo directory, as a cache.
        for target in owner_check.TARGETS:
            own = root / owner_check.RUST_DIR / target / "debug/liboffline_yt_core.so"
            self.assertEqual(owner_check.FIXTURE_MARKER, own.read_bytes())
        self.assertEqual("target/owner-check/cargo", owner_check.RUST_DIR)
        gradle = [c for c in commands if c[0] == "./gradlew"]
        self.assertEqual(1, len(gradle))
        self.assertIn("-PoypOwnerCheck", gradle[0])
        self.assertIn(f"-PoypOwnerCheckRustDir={owner_check.RUST_DIR}", gradle[0])
        self.assertEqual(":app:assembleOwnerCheck", gradle[0][-1])

    def test_a_build_that_fails_in_gradle_leaves_the_ordinary_libraries_as_they_were(self):
        _, ordinary, kept, _ = self.checkout(fail="gradlew")
        self.assertEqual(1, owner_check.main(["build"]))
        self.assert_unchanged(ordinary)
        self.assertFalse(kept.exists())

    def test_a_build_that_fails_in_cargo_leaves_the_ordinary_libraries_as_they_were(self):
        _, ordinary, kept, _ = self.checkout(fail="cargo")
        self.assertEqual(1, owner_check.main(["build"]))
        self.assert_unchanged(ordinary)
        self.assertFalse(kept.exists())

    def test_a_build_puts_no_test_library_where_an_ordinary_build_looks(self):
        _, ordinary, _, _ = self.checkout(existing=False)
        self.assertEqual(0, owner_check.main(["build"]))
        self.assertEqual([], [path for path in ordinary if path.exists()])

    def test_only_the_test_copy_may_package_the_test_libraries(self):
        # Without -PoypOwnerCheck the directory property is ignored.
        self.assertIn(
            'if (ownerCheckRequested) providers.gradleProperty("oypOwnerCheckRustDir").orNull else null',
            GRADLE,
        )
        self.assertIn('"generated/ownerCheckRustJniLibs"', GRADLE)
        self.assertIn('setOf("mergeDebugJniLibFolders", "mergeReleaseJniLibFolders")', GRADLE)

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
