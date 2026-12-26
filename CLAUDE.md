# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Rust core (`core/`, crate `offline-yt-core`) exposed to an Android Compose app (`app/`) through UniFFI.

## Commands

CI parity (docs/BUILDING.md; CI is the executable reference). Workflows may use only `ubuntu-latest` or `ubuntu-24.04` runners (`tests/test_hosted_ci_runner_policy.py`).

- Rust: `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets --all-features -- -D warnings`, `cargo test --workspace --all-features`
- Single Rust integration test: `cargo test -p offline-yt-core --test <file_stem> [name]` (files in `core/tests/`)
- Android: `./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug` (always the repo `./gradlew`; CI also runs `assembleDebugAndroidTest`)
  - Gradle needs `target/{aarch64,x86_64}-linux-android/debug/liboffline_yt_core.so` to exist first (`prepareRustJniLibs` fails otherwise). Build them with `cargo build -p offline-yt-core --target <triple>` using the NDK linker/CC/AR env vars that `ci.yml` sets.
- Single instrumentation class/method (emulator only, see the phone rules below): `./gradlew --no-daemon connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=<fqcn>[#method]`
- Python governance tests (stdlib unittest, from repo root): `python3 -m unittest tests/test_<name>.py`
- UniFFI Kotlin bindings are not checked in. Gradle generates them into `app/build/generated/uniffiKotlin` before every Kotlin compile. `:app:verifyUniffiKotlinBindings` only checks that two generations come out identical. To get a copy to inspect: `cargo build -p offline-yt-core && cargo run -p uniffi-bindgen -- generate target/debug/liboffline_yt_core.so --language kotlin --out-dir target/uniffi-kotlin`. See docs/ANDROID_RUST_FFI_BUILD.md.

Setup: JDK 17, Android SDK `platforms;android-37.0` + `build-tools;37.0.0`, NDK `30.0.16248370` (needed for any Android-ABI Rust build, including the smoke/cold-start/fgs/e2e workflows), `rustup target add aarch64-linux-android x86_64-linux-android` (emulator is x86_64), Rust pinned by `rust-toolchain.toml`.

Android smoke runs through `scripts/run_base_android_smoke.sh` and `scripts/run_required_android_smoke.sh`: they build the APKs once, then run one class per fresh install and `am instrument` process via `scripts/run_instrumentation_class.py` (mirrors `connectedDebugAndroidTest` without Gradle's per-class startup), because bulk runs hit intermittent Compose SnapshotStateObserver cross-thread failures. Do not batch them. A local emulator is available for device tests.
For local emulator runs use `ANDROID_SERIAL=<serial> sh scripts/run_local_device_smoke.sh [--landscape]` (pins rotation, retries install-only failures). Work through `docs/PRE_PHONE_EMULATOR_CHECKLIST.md` before testing on the A54.

Phone (Samsung A54): it holds the owner's real app and Library, which has no backup (`allowBackup=false`). Ask before using it, and always pin the serial (`ANDROID_SERIAL` or `adb -s`); emulators are often attached too.

- Never run instrumented tests or anything that uninstalls or clears the app against `com.ekkus.offlineytplayer` on a phone: `connectedDebugAndroidTest`, `scripts/run_instrumentation_class.py`, `scripts/run_local_device_smoke.sh`, the base and required smoke scripts, `scripts/run_fixture_source_android_test.sh` or the `scripts/run_android_*` scripts. Uninstalling deletes the Library.
  These scripts refuse to act on that id on anything that is not positively an emulator, and refuse when no serial is pinned and more than one device is attached (`scripts/physical_device_guard.py`). `--allow-uninstall-on-physical-device` overrides it; only the owner may decide to pass it. The guard does not cover Gradle or adb run by hand.
- Safe: `ANDROID_SERIAL=<serial> sh scripts/run_a54_acceptance.sh` (selected instrumented classes on a `.bench` copy), `scripts/owner_check.py` (a `.ownercheck` "TEST COPY" for the owner to try by hand) and `scripts/measure_first_frame.py` (timing, `.bench` only).
Before golden tests, run `python3 scripts/register_download_setup_golden_variant.py` (read-only; also disables emulator animations). A smoke class in which every test is skipped counts as a failure (`scripts/assert_android_smoke_execution.py`); a class with only some tests skipped passes, so do not rely on the lane to notice a single skipped test.

## Style

- No Kotlin formatter is configured. A `PostToolUse` hook in `.claude/settings.json` runs rustfmt on edited `.rs` files. Indentation is defined in `.editorconfig`.
- Commits: conventional commits with a lowercase scope (`fix(android): ...`, `test(android): ...`, `ci(android): ...`, `docs: ...`). Work is committed directly on `master`; do not create feature branches or PRs unless asked.
- Run `cargo fmt --all` before committing. Many past commits needed a follow-up `style: apply pinned rustfmt` commit.

## Gotchas

- The open checklist is `docs/TODO_UI_AND_AUDIO_LANGUAGES_2026-12-25.md` (UI redesign and audio languages). The test-coverage checklist (`docs/TEST_COVERAGE_EXPANSION_TODO_2026-11-19.md`, closeout `docs/TEST_COVERAGE_CLOSEOUT_2026-11-21.md`) is fully checked. `docs/OFFLINE_YT_PLAYER_REMEDIATION_TODO_2026-09-17.md` (~240 KB, all items checked) is a historical record: grep it, and don't edit it or use it in place of the current checklist. Never assume an unchecked item is done. Check an item only with evidence naming the production code, the test, the exact SHA and the CI run ID (every workflow job verifies `git rev-parse HEAD == $GITHUB_SHA`). An arm64 cross-build is not arm64 runtime evidence, and Samsung A54 hardware checks stay unchecked until a person runs them.
- Every `actions/upload-artifact` step must be guarded by `github.ref_type == 'tag'`, including failure evidence. Workflows that upload artifacts also trigger on `push.tags: ['**']`. Enforced by `tests/test_actions_artifact_tag_policy.py` (docs/CI_ARTIFACT_TAG_POLICY.md). Workflows trigger on `master` and `ralph/**` branches (Ralph Bridge automation) as well as tags. Android lanes need `concurrency.group: <lane>-${{ github.sha }}` (`tests/test_android_workflow_concurrency.py`).
- Reviewed screenshot hashes for `ProductionComposeGoldenTest` are pinned in the tracked Kotlin source. CI must not modify test source at runtime (`git diff --exit-code` enforces it). Golden evidence is exported via MediaStore before instrumentation teardown; the test fails if evidence is missing.
- UI is portrait-only (ADR 0005): no landscape resources, rotate actions, horizontal scrolling, or controls that need scrolling. Only the Library and Downloads lists may scroll. Large text is the exception (ADR 0005's 2026-12-24 amendment): above 1.3x a screen may have one scrolling body between its title and its fixed actions, and at 1.3x on a 320 by 640 dp screen the Settings list and its Downloads, Storage and About pages may scroll. The one exception is Player fullscreen, which rotates to landscape at runtime (ADR 0006); `MainActivity` stays portrait-locked in the manifest and handles rotation itself. Screen-test hosts (`ComponentActivity` from `createComposeRule`, `FullscreenTestHostActivity`) are portrait-locked in `app/src/debug/AndroidManifest.xml`, so a sideways device cannot turn screen tests into landscape tests.
- Provider-specific extraction stays behind the `MediaSource` adapter, never in generic UI or library APIs. Keep Android lifecycle/UI/notification/Media3 code out of the Rust core, and keep the Rust/Android boundary coarse-grained.
- Prefer deterministic fixtures and the local HTTP fixture server over live network. Live YouTube tests belong only in `youtube-live-smoke.yml`.
- The legal/policy release gate is human-only. The project licence is Apache-2.0 (root `LICENSE`, SPDX `Apache-2.0` in `Cargo.toml`, see `docs/LICENSE_DECISION.md`); it is not a distribution approval.
