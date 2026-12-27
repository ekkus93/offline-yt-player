# Android smoke inclusion decisions: four device classes

2026-12-27 · Record for NEXT-10 (FIX-14). No checklist box is checked by this document.

## Decisions

All four classes are **included in the base smoke lane** (`scripts/run_base_android_smoke.sh`). None is in the required lane (`scripts/run_required_android_smoke.sh`); the base lane already gives each a fresh install, its own `am instrument` process and a check that a test executed, so a second run would only add time. None is in another lane or in `scripts/run_a54_acceptance.sh`. These record what the repository does; no separate owner decision on the list is recorded in it (the earlier open item is in `docs/TODO_UI_AND_AUDIO_LANGUAGES_2026-12-25.md`, "Decide which existing device classes join CI's smoke lists").

| Class | Package | Driver line | Added to the lane by | Tests | Why it is in the lane |
|---|---|---|---|---|---|
| `PlaybackServiceMediaButtonStartInstrumentedTest` | `com.ekkus.offlineytplayer.playback` | 73 | `5b9b0cc` (2026-12-26) | 1 | A media-button foreground start of the stopped playback service must not crash the app. Only a device shows the platform kill. |
| `DownloadForegroundStopRaceInstrumentedTest` | `com.ekkus.offlineytplayer.downloads` | 69 | `5b9b0cc` (2026-12-26) | 3 | Orderings between the pre-API-34 download service stopping and a new start or cancel. |
| `PlayerAudioLanguageInstrumentedTest` | `com.ekkus.offlineytplayer.ui` | 62 | `614123d` (2026-12-26) | 27 | Audio language switching in the Player (ADR 0008) with real decoders. |
| `CollectionScreensInstrumentedTest` | `com.ekkus.offlineytplayer.ui` | 80 | `5b9b0cc` (2026-12-26) | 4 | Library list/grid and search, and Downloads rows, in real Compose. |

Driver line numbers are at `39035c9`. `git log -S<class> -- scripts tests .github` gives the adding commit.

## Driver contracts

- `scripts/run_base_android_smoke.sh`: the class list; builds the APKs once, runs one class per `scripts/run_instrumentation_class.py` invocation and requires executed tests through `scripts/assert_android_smoke_execution.py`.
- `tests/test_run_base_android_smoke.py`: `test_every_base_class_runs_in_its_own_invocation_and_keeps_evidence` (line 133) requires 53 distinct classes, one invocation each; `driver_classes()` (line 75) reads them from the driver, so it does not name these four. `test_smoke_workflow_uses_the_driver_instead_of_a_comma_delimited_class_list` (line 222) pins the workflow to the driver. `ci.yml` runs this file (line 40).
- `tests/test_android_instrumentation_coverage.py`: `test_every_instrumentation_class_is_run_by_a_workflow_or_excluded` (line 62) fails when a class is named by no workflow or script a workflow runs. It is the only contract that would notice one of these four being dropped. **No workflow runs this file.**

Recommendation (not done here): add `python3 -m unittest tests/test_android_instrumentation_coverage.py` to `ci.yml`.

## Supported API executions

`minSdk` 26, `targetSdk` 36.

| Workflow | API | Runs these four? |
|---|---|---|
| Android smoke (`android-smoke.yml`, `API 29 instrumentation smoke`) | 29 | Yes, all four, through the base lane. |
| Android API compatibility matrix (`android-api-matrix.yml`, `scripts/run_android_api_matrix.sh`) | 26, 33, 34 | No. It runs four other classes. |
| Other Android workflows (cold start, FGS timeout, fixture source, real network, coverage) | 29, 35 | No. |

So CI executes these classes on API 29 only. The measurements below add local executions on API 29 and API 36. No execution on API 26, 33, 34 or 35 is recorded. `DownloadForegroundStopRaceInstrumentedTest` concerns the pre-API-34 service; its pass on API 36 is not evidence about an older service path there.

## Measured runtime: CI

GitHub Android smoke run [52060773937](https://github.com/ekkus93/offline-yt-player/actions/runs/52060773937), head `8deeaec`, success; API 29 `default` x86_64 on `ubuntu-24.04` (image 20261129.29.1), `-gpu swiftshader_indirect -memory 1536`. The four classes are unchanged between `8deeaec` and `39035c9`. Each figure is the time from the driver's `ANDROID_BASE_SMOKE_RUNNING` line to its `ANDROID_SMOKE_EXECUTED` line (install, run, uninstall). One sample each; the log gives no test counts.

| Class | Seconds |
|---|---|
| `PlaybackServiceMediaButtonStartInstrumentedTest` | 48.5 |
| `DownloadForegroundStopRaceInstrumentedTest` | 14.5 |
| `PlayerAudioLanguageInstrumentedTest` | 98.9 |
| `CollectionScreensInstrumentedTest` | 11.9 |
| Sum | 173.8 |

## Measured runtime: local emulators

**These are local measurements, not CI.** Revision `39035c9`; APKs `app-debug.apk` sha256 `d678b2f1272f5f09b289f28dc5011b2fa1e514c36c9cdfca64d132b354e70fe4`, test APK `c9c55a9e4f92020bbe9f5dbc6bb65c9906542e6b240954c28718447fb6fc88d9`. Host with 16 hardware threads, **heavily loaded by other sessions' builds and emulators (load about 14 to 34)**, so treat the figures as upper bounds and do not compare the two API levels as if the host were equal (API 36 ran under more load). Android emulator 37.2.13.0, `-read-only -no-snapshot -no-window -no-audio`.

- API 29: AVD `ci29`, `system-images;android-29;default;x86_64` revision 8, 320x640 at 160 dpi.
- API 36: AVD `a54like36`, `system-images;android-36;google_apis;x86_64` revision 7, 1080x2340 at 450 dpi, `-memory 2048`. A "System UI isn't responding" dialog appeared after boot and was dismissed with "Wait" before the runs.

Command, one class at a time: `ANDROID_SERIAL=<serial> python3 scripts/run_instrumentation_class.py --class <fqcn>`. "Wall" is the whole command (install, run, uninstall); "`am`" is instrumentation's own time.

| Class | API 29 wall s, median (range) | API 36 wall s, median (range) | CI API 29 s |
|---|---|---|---|
| Media-button start | 53.0 (49.1–53.1) | 52.2 (50.6–57.2) | 48.5 |
| Foreground stop race | 17.8 (17.4–19.6) | 20.0 (15.7–20.7) | 14.5 |
| Player audio language | 175.1 (172.1–209.5) | 280.6 (275.0–300.3) | 98.9 |
| Collection screens | 26.3 (17.8–26.5) | 22.5 (21.8–30.2) | 11.9 |

### API 29 raw

| Class (…InstrumentedTest) | Run | Wall s | `am` s | tests / failed / skipped | Load before (1, 5, 15 min) | Load after |
|---|---|---|---|---|---|---|
| CollectionScreens | 1 | 26.3 | 19.381 | 4 / 0 / 0 | 22.93 20.99 12.00 | 24.22 21.41 12.38 |
| CollectionScreens | 2 | 26.5 | 15.842 | 4 / 0 / 0 | 29.10 24.80 15.76 | 27.10 24.70 16.01 |
| CollectionScreens | 3 | 17.8 | 12.053 | 4 / 0 / 0 | 21.08 23.65 17.63 | 19.78 23.24 17.59 |
| DownloadForegroundStopRace | 1 | 17.8 | 12.616 | 3 / 0 / 0 | 15.68 12.66 7.26 | 17.13 13.11 7.49 |
| DownloadForegroundStopRace | 2 | 17.4 | 12.163 | 3 / 0 / 0 | 22.62 21.47 12.93 | 21.45 21.28 13.00 |
| DownloadForegroundStopRace | 3 | 19.6 | 13.207 | 3 / 0 / 0 | 22.48 23.96 16.23 | 22.02 23.77 16.33 |
| PlaybackServiceMediaButtonStart | 1 | 49.1 | 45.018 | 1 / 0 / 0 | 14.52 12.05 6.78 | 15.68 12.66 7.26 |
| PlaybackServiceMediaButtonStart | 2 | 53.0 | 45.043 | 1 / 0 / 0 | 24.22 21.41 12.38 | 22.62 21.47 12.93 |
| PlaybackServiceMediaButtonStart | 3 | 53.1 | 45.032 | 1 / 0 / 0 | 27.10 24.70 16.01 | 22.48 23.96 16.23 |
| PlayerAudioLanguage | 1 | 209.5 | 197.113 | 27 / 0 / 0 | 17.13 13.11 7.49 | 22.93 20.99 12.00 |
| PlayerAudioLanguage | 2 | 175.1 | 170.344 | 27 / 0 / 0 | 21.45 21.28 13.00 | 29.10 24.80 15.76 |
| PlayerAudioLanguage | 3 | 172.1 | 166.043 | 27 / 1 / 0 | 22.02 23.77 16.33 | 21.08 23.65 17.63 |

### API 36 raw

| Class (…InstrumentedTest) | Run | Wall s | `am` s | tests / failed / skipped | Load before (1, 5, 15 min) | Load after |
|---|---|---|---|---|---|---|
| CollectionScreens | 1 | 30.2 | 20.436 | 4 / 0 / 0 | 33.47 29.85 23.24 | 34.23 30.32 23.60 |
| CollectionScreens | 2 | 21.8 | 15.175 | 4 / 0 / 0 | 31.77 31.52 26.22 | 29.47 31.00 26.16 |
| CollectionScreens | 3 | 22.5 | 15.527 | 4 / 0 / 0 | 31.40 31.41 27.77 | 31.96 31.55 27.90 |
| DownloadForegroundStopRace | 1 | 20.7 | 12.532 | 3 / 0 / 0 | 27.67 26.28 20.07 | 27.30 26.29 20.21 |
| DownloadForegroundStopRace | 2 | 20.0 | 12.501 | 3 / 0 / 0 | 32.59 30.54 24.06 | 30.24 30.14 24.07 |
| DownloadForegroundStopRace | 3 | 15.7 | 11.356 | 3 / 0 / 0 | 22.75 29.07 25.76 | 25.53 29.27 25.90 |
| PlaybackServiceMediaButtonStart | 1 | 57.2 | 45.045 | 1 / 0 / 0 | 30.29 26.22 19.66 | 27.67 26.28 20.07 |
| PlaybackServiceMediaButtonStart | 2 | 52.2 | 45.065 | 1 / 0 / 0 | 34.23 30.32 23.60 | 32.59 30.54 24.06 |
| PlaybackServiceMediaButtonStart | 3 | 50.6 | 45.015 | 1 / 0 / 0 | 29.47 31.00 26.16 | 22.75 29.07 25.76 |
| PlayerAudioLanguage | 1 | 280.6 | 271.995 | 27 / 0 / 0 | 27.30 26.29 20.21 | 33.47 29.85 23.24 |
| PlayerAudioLanguage | 2 | 275.0 | 270.047 | 27 / 0 / 0 | 30.24 30.14 24.07 | 31.77 31.52 26.22 |
| PlayerAudioLanguage | 3 | 300.3 | 295.379 | 27 / 0 / 0 | 25.53 29.27 25.90 | 31.40 31.41 27.77 |

## One local failure

API 29, `PlayerAudioLanguageInstrumentedTest`, run 3 of 3: `moreThanEightAudioFilesSwitchByReloading` failed, "the video flashed to the shutter expected:<0> but was:<2>" (line 462), under load about 22. Runs 1 and 2, all three API 36 runs and the CI run passed. No cause was established. The method alone was then run 5 more times on the same AVD (load about 22 to 27) and passed all 5. It should be treated as a possible flake of the smoke lane until it is explained.
