# Handoff to Codex — 2026-12-15

Written by Claude Code at 15:25 PST on 2026-12-15, at `master` = `3c99b6d` (same as `origin/master`). This is a snapshot: check `git log` and CI before relying on it.

## Read first

1. `CLAUDE.md` (repo root). It applies to Codex too: commands, CI parity, setup, style and gotchas. There is no `AGENTS.md`.
2. `README.md` for setup, build, test and install.
3. `docs/TEST_COVERAGE_EXPANSION_TODO_2026-11-19.md`, the most recent checklist. All 62 items are checked. COV-408 was accepted by the owner with some hardware checks not run (see below).

This is a personal-use app for the owner (Phillip). The legal/policy release gate only matters for public distribution and is human-only.

## Where the project is

No feature work is half-finished. Recent commits on `master`:

| Commit | Change | CI |
|---|---|---|
| `8ecc102` | Player background and insets; status bar icons follow the theme | green |
| `f64167c` | README rewrite with screenshots | 11/11 |
| `d6f7b93` | Downloads message clears when its download changes state | 11/11 |
| `680c70e` | God files split into one file per screen (pure move) | 11/11, first attempt |
| `3c22bfd` | Player stays open across Activity recreation | 11/11, first attempt |
| `3c99b6d` | `AddScreen` and `LibraryScreen` broken into smaller functions | 10/11 passed; **Android smoke still running** when this was written |

## What's left

### 1. Confirm CI for `3c99b6d`

Android smoke (run `49672250536`) was still in progress. It runs the golden screenshot tests, which were **not** run locally for this refactor.

```sh
gh run view 49672250536
gh run list --commit 3c99b6d95e44e9daa1080fc038a6299bacd395da
```

If a golden differs, treat it as a regression from the refactor first. Do not re-pin golden hashes without the owner reviewing the screenshots.

### 2. Known bug: selected audio track is not re-applied after recreation

Introduced as an incomplete part of `3c22bfd`. Found by reading the code; not reproduced on a device.

- `selectedAudioIndex` is saved with `rememberSaveable` in `ui/PlaybackScreen.kt`.
- On reconnect (the `future.addListener` block, ~line 207) the code calls `connected.applySubtitleSelection(...)` but never `connected.applyAudioSelection(...)`. The latter is only called from the Audio control's click handler (~line 471).
- Expected effect: after a dark-mode/font-size change, a video with several audio tracks can play the default track while the UI shows the previously chosen one.
- Likely fix: apply the audio selection on reconnect too (check that tracks are available at that point; it may need to wait for `onTracksChanged`/ready), and add a test.

The A54 verification of `3c22bfd` covered only: player stays open, position kept, playing stays playing, paused stays paused. Restoring subtitle choice, audio choice and fullscreen was not checked on a device, and there is no automated test of a full recreation of the real screen.

### 3. Optional, not requested yet

- More Kotlin JVM tests. Line coverage was 36% at `39e2fe7`; screen code is mostly covered only by device tests.
- `AddScreen` (238 lines) and `LibraryScreen` (216) are still longish because their handlers are local functions sharing screen state. Going further would need state-holder classes; my view was that it isn't worth it.
- `ProductionComposeBehaviorTest#paste_button_reads_clipboard_into_add_input` failed once on an API 36 emulator and then passed on every rerun; Paste works on the A54. Probably a flake, only worth revisiting if it recurs.

### 4. Needs the owner

- COV-408 checks that were never run: Bluetooth media controls, a real incoming phone call, and a person's UI walkthrough on the A54.
- The A54's Downloads screen had 13 stale test records from before the Remove fix (`28c050b`). Clearing app storage would remove them but also resets settings. Owner's decision.

## How we've been working

- **Ask the owner before every commit and every push.** Approval for one doesn't carry to the next.
- Commit directly on `master`, no branches or PRs. Conventional commits with a lowercase scope.
- No `Co-Authored-By` trailer: a global commit-msg hook rejects it.
- After a push, watch all 11 workflows for that SHA to completion.
- Scratch files go in the gitignored `tmp/` in the repo, not `/tmp`. Leave `tmp/shots` alone.
- Live YouTube tests only with the owner's OK.
- Don't run Gradle while a device test run is using the same checkout.

## Devices

- `adb` is not on `PATH`: `export PATH=$HOME/Android/Sdk/platform-tools:$PATH`. Always pin `ANDROID_SERIAL`.
- The adb server is shared with other sessions: don't kill, restart or start another one. When it restarts anyway, `adb reverse` mappings drop and need re-adding.
- **Samsung A54** (`R5CW31AX4FL`, Android 16) is shared with other sessions; the owner decides who has it. It was released at the end of this session, so **ask before using it**. Never enter the PIN or grant app permissions on it. `connectedDebugAndroidTest` uninstalls the app and wipes its data.
- **Emulators:** `ci29` (API 29, used on port 5580) and `readme36` (API 36, port 5590) are stopped and free to use. `a54like36` (port 5560) is running and another session uses it: leave it alone.

## Useful commands and local helpers

```sh
# CI-parity Android build (needs the two Rust .so files first; see CLAUDE.md)
./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug assembleDebugAndroidTest

# One instrumentation class, the way CI runs it
ANDROID_SERIAL=emulator-5580 python3 scripts/run_instrumentation_class.py \
  --class com.ekkus.offlineytplayer.ui.ProductionComposeBehaviorTest
```

Untracked helpers in `tmp/` (this machine only):

- `tmp/watch_ci.sh <full-sha>`: waits for the workflow runs of a commit and prints pass/fail for each.
- `tmp/ui.py dump | tap <text> | shot <name>`: inspect and drive the app over adb.
- `tmp/retry_server.py`: local HTTP server used to serve test videos (with `adb reverse tcp:8770 tcp:8770`).

## Where the code lives now

Older docs mention `AppShell.kt` and `LibraryDownloads.kt` as they were before the split. Current layout under `app/src/main/java/com/ekkus/offlineytplayer/`:

- `ui/AppShell.kt`: navigation and bottom bar
- `ui/AddScreen.kt`, `ui/DownloadSetupCard.kt`, `ui/DownloadSetupModels.kt`: Add flow (`downloadSetupFor` is in the models file)
- `ui/LibraryScreen.kt`, `ui/DownloadsScreen.kt`, `ui/CollectionCommon.kt`: Library and Downloads
- `ui/SettingsScreens.kt`: Settings
- `ui/PlaybackScreen.kt`, `ui/PlaybackAssetSaver.kt`, `ui/PlayerFullscreen.kt`: Player
- `CoreScreenStateMapping.kt`: Rust core results to screen state
