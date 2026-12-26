# Offline YT Player

[![CI](https://github.com/ekkus93/offline-yt-player/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/ekkus93/offline-yt-player/actions/workflows/ci.yml)
[![Android smoke](https://github.com/ekkus93/offline-yt-player/actions/workflows/android-smoke.yml/badge.svg?branch=master)](https://github.com/ekkus93/offline-yt-player/actions/workflows/android-smoke.yml)

An Android app for saving videos to your phone and watching them offline. Paste or share a link, pick a quality, and the app downloads it in the background. Downloads pause when you lose the network (or leave Wi-Fi, if you choose Wi-Fi only), resume where they stopped, and retry on their own. Finished videos go into a local library and play with no connection.

It accepts YouTube video links and direct links to `.mp4`, `.m4v`, `.webm`, `.m4a` and `.mp3` files. Playlists, channel pages, and anything behind a login, paywall or DRM are not supported.

<p align="center">
  <img src="docs/screenshots/library.png" width="200" alt="Library with four downloaded videos">
  <img src="docs/screenshots/add.png" width="200" alt="Add screen with a link ready to download">
  <img src="docs/screenshots/downloads.png" width="200" alt="Downloads screen with one download in progress">
  <img src="docs/screenshots/player.png" width="200" alt="Offline player">
</p>

> This is a personal project. Use it only for media you own or have permission to keep. Public distribution (an app store or shared APKs) is blocked until the legal and provider-policy review in [`docs/LEGAL_POLICY_RELEASE_GATE.md`](docs/LEGAL_POLICY_RELEASE_GATE.md) is done.

## How it is built

- `core/` — Rust crate `offline-yt-core`: source adapters (YouTube, direct links), download queue with pause/resume/retry, HTTP transfer, SQLite persistence and the local library.
- `app/` — Android app in Kotlin with Jetpack Compose, Material 3 and Media3. It owns the UI, background downloads (user-initiated data-transfer jobs on Android 14+, a foreground service before that), notifications, share intents and playback.
- The two are joined with [UniFFI](https://mozilla.github.io/uniffi-rs/). Gradle generates the Kotlin bindings on every build; they are not checked in.
- `docs/` — specifications, ADRs (`docs/adr/`) and test evidence.

The UI is portrait only, except the player's fullscreen mode, which turns to landscape ([ADR 0005](docs/adr/0005-portrait-only-ui.md), [ADR 0006](docs/adr/0006-landscape-fullscreen-playback.md)). The app supports Android 8.0 (API 26) and later.

## Set up the development environment

CI runs on Ubuntu 24.04 and is the reference for the exact setup ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)). You need:

| Tool | Version |
| --- | --- |
| Rust | 1.98.1, pinned by `rust-toolchain.toml` (rustup installs it on first use) |
| JDK | 17 |
| Android SDK | `platforms;android-37.0`, `build-tools;37.0.0` |
| Android NDK | `30.0.16248370` |
| Gradle | use the repo's `./gradlew`, not a system Gradle |

```bash
git clone https://github.com/ekkus93/offline-yt-player.git
cd offline-yt-player

rustup target add aarch64-linux-android x86_64-linux-android
sdkmanager "platforms;android-37.0" "build-tools;37.0.0" "ndk;30.0.16248370"
```

Point Cargo at the NDK's compilers (adjust `ANDROID_HOME` to your SDK location):

```bash
export ANDROID_HOME=$HOME/Android/Sdk
NDK_BIN=$ANDROID_HOME/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$NDK_BIN/aarch64-linux-android26-clang
export CC_aarch64_linux_android=$NDK_BIN/aarch64-linux-android26-clang
export AR_aarch64_linux_android=$NDK_BIN/llvm-ar
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER=$NDK_BIN/x86_64-linux-android26-clang
export CC_x86_64_linux_android=$NDK_BIN/x86_64-linux-android26-clang
export AR_x86_64_linux_android=$NDK_BIN/llvm-ar
```

More detail, including emulator setup and native-loading problems, is in [`docs/BUILDING.md`](docs/BUILDING.md) and [`docs/ANDROID_RUST_FFI_BUILD.md`](docs/ANDROID_RUST_FFI_BUILD.md).

## Build

Build the Rust core for both Android ABIs first: phones are `arm64-v8a`, the emulator is `x86_64`. Gradle packages these libraries and stops with an error if they are missing.

```bash
cargo build -p offline-yt-core --target aarch64-linux-android
cargo build -p offline-yt-core --target x86_64-linux-android
```

Then build the debug APK:

```bash
./gradlew --no-daemon assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Run the tests

These are the same checks CI runs on every push:

```bash
# Rust: formatting, lints, unit and integration tests
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --all-features -- -D warnings
cargo test --workspace --all-features

# Android: lint, JVM unit tests, debug build, instrumentation-test APK
./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug assembleDebugAndroidTest

# Repository policy tests
python3 -m unittest discover -s tests -p 'test_*.py'
```

Run a single Rust integration test with `cargo test -p offline-yt-core --test <file_stem> [name]` (files are in `core/tests/`).

Device tests run on an emulator. **Do not run them on a phone that has the app installed:** they uninstall it, which deletes its Library, and there is no backup. (For a phone, `scripts/run_a54_acceptance.sh` runs selected tests on a separate copy of the app.) Run one class with:

```bash
./gradlew --no-daemon connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.ekkus.offlineytplayer.<Class>
```

The full device suite runs one class per fresh install, as CI does:

```bash
ANDROID_SERIAL=<emulator serial> sh scripts/run_local_device_smoke.sh
```

## Install on your phone

There are no published releases; install a build you made yourself.

1. On the phone, turn on **Developer options** and **USB debugging**, then connect it by USB and accept the prompt.
2. Check that it is listed: `adb devices`
3. Install (or update) the app:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

Allow notifications when the app asks, so it can show download progress. To add a video, share a link to **Offline YT Player** from another app, or paste it on the **Add** tab.

## Documentation

- [`docs/OFFLINE_YT_PLAYER_SPEC.md`](docs/OFFLINE_YT_PLAYER_SPEC.md) — product and engineering requirements
- [`docs/UI_UX_SPEC_2026-12-23.md`](docs/UI_UX_SPEC_2026-12-23.md) — the reference for the UI (accepted 2026-12-26); it wins over older documents where they disagree
- [`docs/ANDROID_BACKGROUND_EXECUTION.md`](docs/ANDROID_BACKGROUND_EXECUTION.md) — how downloads run in the background
- [`docs/adr/`](docs/adr/) — architecture decisions
- [`docs/TEST_COVERAGE_CLOSEOUT_2026-11-21.md`](docs/TEST_COVERAGE_CLOSEOUT_2026-11-21.md) — test coverage and qualification status

## License

[Apache-2.0](LICENSE). The license covers this code; it is not permission to download or redistribute anyone else's content.
