# Pre-phone emulator checklist

Run these on emulators before handing a build to the Samsung A54 (or any physical phone). The phone
time is then spent only on what an emulator cannot show. Background: the 2026-12-13 A54 session
found three problems the CI emulator had not:

| Phone finding | Why the CI emulator missed it | Emulator check below |
| --- | --- | --- |
| Compose screen tests timed out with the phone lying sideways (auto-rotate on, landscape app in front) | The CI emulator is always portrait | Step 3, forced-landscape pass |
| Gradle "Failed to install APK" although the install finished | Emulator installs are instant; Samsung verification takes ~4.5 s | `run_local_device_smoke.sh` retried install-only failures (emulator only now, see below) |
| Every Analyze failed (YouTube served streaming-only formats) | No automated test talks to live YouTube, by design | Step 5, manual live check |

## Emulators

| Name | Image | Screen | Purpose |
| --- | --- | --- | --- |
| `ci29` | `system-images;android-29;default;x86_64` (the `target: default` image `android-smoke.yml` uses) | CI default, 320x640 @ 160 dpi | Same as the Android smoke lane; the only one goldens are pinned for |
| `a54like36` | `system-images;android-36;google_apis;x86_64` | 1080x2340 @ 450 dpi, font scale 1.1 | Close to the A54 (Android 16 / API 36, FHD+) |

Create `a54like36` once (needs ~10 GB free for the image and the AVD):

```sh
sdkmanager --install "system-images;android-36;google_apis;x86_64"
echo no | avdmanager create avd -n a54like36 -k "system-images;android-36;google_apis;x86_64" -d pixel_6
sed -i -e 's/^hw.lcd.width=.*/hw.lcd.width=1080/' -e 's/^hw.lcd.height=.*/hw.lcd.height=2340/' \
    -e 's/^hw.lcd.density=.*/hw.lcd.density=450/' ~/.android/avd/a54like36.avd/config.ini
emulator -avd a54like36 -port 5560 -no-window -gpu swiftshader_indirect -no-audio -no-boot-anim -no-snapshot &
adb -s emulator-5560 wait-for-device
adb -s emulator-5560 shell settings put system font_scale 1.1
```

The x86_64 Rust core must be built before Gradle runs (see `CLAUDE.md`). Always pin the device with
`ANDROID_SERIAL`, since emulators and the phone are often attached at the same time.

## Checklist

1. **CI-parity host checks pass** on the exact commit: Rust fmt/clippy/tests, `./gradlew --no-daemon
   lintDebug testDebugUnitTest assembleDebug assembleDebugAndroidTest`, and the Python governance tests.
2. **Required smoke, portrait, on `a54like36`:**
   `ANDROID_SERIAL=emulator-5560 sh scripts/run_local_device_smoke.sh`
3. **Required smoke, forced landscape, on `a54like36`:**
   `ANDROID_SERIAL=emulator-5560 sh scripts/run_local_device_smoke.sh --landscape`
   The screen-test hosts are portrait-locked, so this must pass too. A failure here means a test or
   screen depends on the device's orientation.
4. **Goldens on `ci29` only** (hashes are pinned per CI emulator variant; other screens will not match):
   `python3 scripts/register_download_setup_golden_variant.py`, then run
   `ProductionComposeGoldenTest` with `ANDROID_SERIAL=emulator-5558`. Never pin new hashes without review.
5. **Manual live check on `a54like36`** (needs the user's OK, because it contacts live YouTube): install
   the debug build (`GITHUB_SHA=$(git rev-parse HEAD) ./gradlew --no-daemon assembleDebug`, then
   `adb install -r`), confirm Settings > About shows the commit, paste a known public video link on Add,
   and press Analyze. Expect either quality choices, or a clear final message, never a silent failure
   or an "analyze again" loop. If quality choices appear, download one and play it offline in
   portrait and fullscreen.
6. **Record results**: the commit SHA, which steps passed, and anything skipped.

## What stays on the phone

Only these need the A54 after the list above passes:

- arm64 runtime (COV-705): the packaged `arm64-v8a` core loading through JNA on real hardware.
- Samsung battery, background and network behaviour (COV-408), including notification and
  foreground-service handling under One UI.
- Real-world feel: install time, touch targets, rotation from the sensor, the final download and
  offline playback check.

**Never run instrumented tests against the real app (`com.ekkus.offlineytplayer`) on a phone.**
`connectedDebugAndroidTest`, `scripts/run_instrumentation_class.py`, `scripts/run_local_device_smoke.sh`
and the base and required smoke scripts uninstall the app, which deletes its Library. There is no
backup (`allowBackup=false`).
These scripts refuse to act on that id on anything that is not positively an emulator, and refuse when no serial is pinned and more than one device is attached (`scripts/physical_device_guard.py`). `--allow-uninstall-on-physical-device` overrides it; only the owner may decide to pass it. The guard does not cover Gradle or adb run by hand.

Ask the owner before using the phone, and pin its serial (`ANDROID_SERIAL` or `adb -s`). These are
safe, because they use a separate application id:

- `ANDROID_SERIAL=<phone serial> sh scripts/run_a54_acceptance.sh` runs selected instrumented classes
  on a `.bench` copy. `--fixture-core` selects the two successful-add classes. See the script's header
  for what each form needs. It does not run the required smoke suite.
- `python3 scripts/owner_check.py` installs a `.ownercheck` "TEST COPY" for the owner to try by hand.
  Its header lists the commands.
- `python3 scripts/measure_first_frame.py` times a `.bench` release build made by
  `scripts/build_measurement_apks.sh`.

Hardware checklist items still need a person to sign off the results.
