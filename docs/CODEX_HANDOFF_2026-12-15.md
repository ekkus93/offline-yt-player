# Handoff to Codex — 2026-12-15

Written by Claude Code on 2026-12-15 and updated after the audio-track fix landed: `master` = `ab9ff10` plus this document (updated 2026-12-23). This is a snapshot: check `git log` and CI before relying on it.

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
| `3c99b6d` | `AddScreen` and `LibraryScreen` broken into smaller functions | 11/11 (goldens unchanged) |
| `4d4bdd5` | This handoff document | docs only, no workflows ran |
| `fc066f4` | Re-apply the chosen audio track when the player is recreated | 11/11, first attempt (smoke `51366825563`) |
| `6ed4ab4` | Handoff update | docs only, no workflows ran |
| `a4b562e` | 17 new JVM unit tests (shared-link parsing, core error messages, waiting-download selection, connectivity gate policy) | 11/11 (smoke `51380553349`) |
| `f227b25`, `f19ad31` | Handoff updates (emulators removed; Audio control finding) | docs only, no workflows ran |
| `ec913ba` | YouTube captions are requested as WebVTT, so downloaded subtitles are playable | 11/11, first attempt (smoke `51397528085`) |
| `64e622e` | Handoff update (A54 checks, subtitle fix) | docs only, no workflows ran |
| `b3d911a` | A clear final message when YouTube will not serve a video (replaces "Analyze again") | 11/11; Android smoke passed on the second attempt (see below) |
| `cd28771` | Handoff update (unavailable-video finding) | docs only, no workflows ran |
| `61595a0` | The player's Audio control offers the audio tracks inside the playing media | 11/11, first attempt (smoke `51415218179`) |

## What's left

### 1. Nothing is open from the earlier items

- CI for `3c99b6d` (the screen refactor) passed 11/11, so the golden screenshot tests are unaffected.
- The audio-track bug found at handoff time is fixed in `fc066f4`: the saved audio track is re-applied when the player is restored after Activity recreation. `PlaybackSessionBehaviorInstrumentedTest` now checks it with a two-track (eng/fra) fixture and `StateRestorationTester`. The test fails without the fix; the class passed 24/24 on API 29 (before that emulator was deleted).
- **The Audio control now works for files that contain more than one audio track (`61595a0`), but not for YouTube downloads.** `LibraryPlaybackRoute.playbackAssetCandidate` (`ui/LibraryScreen.kt`) still never fills `LocalPlaybackAsset.audioTracks` (nothing in production constructs a `LocalAudioTrack`), and the core downloads one audio stream per item, so before `61595a0` the control was always disabled (seen on the A54 on 2026-12-15: Subtitles and Audio greyed out for a direct-link download). `PortraitPlayerScreen` (`ui/PlaybackScreen.kt`) now also listens to `Player.Listener.onTracksChanged`, lists the audio track groups Media3 reports for the playing media, labels them with `LocalPlaybackPolicy.detectedAudioLabels` (language name in the device locale, then the container's label, then "Track N", repeats numbered) and selects with an exact `TrackSelectionOverride`. It is enabled only with more than one track; a choice made earlier is re-applied once, when the tracks are first known after connecting. Persisted `audioTracks`, when a caller supplies them, keep the old language-based path. Tests: `DetectedAudioLabelsTest` (6) and two `PlaybackSessionBehaviorInstrumentedTest` cases that drive the real screen (a two-audio file with no metadata: enabled, switch, switch back, choice kept after recreation; a single-audio file: disabled). With the restore step removed the recreation test fails. **Checked on the A54 on 2026-12-23** (Android 16, build `61595a0`, a 2-minute `ffmpeg` test file with two AAC tracks tagged `eng`/`fra`, downloaded as a direct link through the real Add screen and played from the Library): the Audio button was enabled and read "Audio: English"; one tap gave "Audio: French" with playback continuing; two dark/light switches kept "Audio: French" with the player open and playing; the next tap wrapped to English; leaving and reopening the video showed French, matching the session's selection. Subtitles stayed greyed out (the file has none). What was *not* confirmed on the phone is that the sound itself changed: only the button state was observed (the emulator test checks the session's selected track). The test video was removed from the Library, which also removed its Downloads record. The design in `docs/RMD_905_AUDIO_TRACK_CONTROLS_RECONCILIATION_2026-09-29.md` (labels only from persisted tracks) is superseded for the production route.
- **Checked on the A54 on 2026-12-23** (Android 16, a live YouTube download, build `3c22bfd`): with the player open, switching dark mode to light and back kept the player open and playing, kept the chosen subtitle track (Off) and the position, and kept fullscreen (landscape, still playing). Still not covered by an automated test of the real screen: that was a manual check only.
- **Fixed in `ec913ba`: downloaded YouTube subtitles could never display.** YouTube's caption URLs carry `fmt=srv3` (timed-text XML), and the extractor saved that XML as `en.vtt`, so the player showed "Some local subtitles are missing or invalid". `with_webvtt_format` (`core/src/youtube_source/parse.rs`) now replaces `fmt` with `vtt` (it is not a signed parameter), and the rewritten URL is length-checked against `validate_http_url`'s 4096-byte limit. Verified on the A54: `en.vtt` starts with `WEBVTT`, the warning is gone and captions render (CC badge, caption text over the video). Before this commit, no YouTube caption could have worked, so the earlier subtitle-related tests all used fixtures.
- **"Me at the zoo" (`jNQXAC9IJRY`) is not an extractor bug: YouTube itself reports it unavailable.** On 2026-12-23, from the owner's network, the Innertube ANDROID, WEB and MWEB clients all returned `playabilityStatus` `ERROR: This video is unavailable`, the watch page said the same, and `https://www.youtube.com/oembed` returned 404 (a control video returned 200). The cause (removal, region, restriction) is unknown. The real bug was the app's message: the core already reports this as `SourceChanged` with the fixed text "YouTube did not make this media playable to this request" (`youtube.playback_rejected`), but `SourceAnalysisUseCase.classify` turned every `SourceChanged` into "Source metadata changed or could not be parsed. Analyze again." Fixed in `b3d911a`: that message and the sign-in one ("YouTube requires sign-in for this request") now give a final, non-retryable message ("YouTube says this video isn't available to the app. It may be removed, private or restricted. Analyzing again won't help."). The Kotlin side matches the core's exact strings, and a Rust test (`playability_refusals_use_the_fixed_messages_the_app_matches_on`) pins them, so rewording them in `core/src/youtube_source/parse.rs` must be mirrored in `SourceAnalysisUseCase.kt`. Verified on the A54. To inspect a video yourself, POST the Innertube ANDROID request built in `core/src/youtube_source.rs` (`innertube_android_request`) to `https://www.youtube.com/youtubei/v1/player?prettyPrint=false`; the manual live test is `OYP_LIVE_YOUTUBE_VIDEO_ID=<id> cargo test -p offline-yt-core --lib live_youtube_resolves_real_metadata_and_formats -- --ignored --nocapture`.
- **Known flake seen on `b3d911a`:** Android smoke's API 29 job failed once in `DuplicateProviderOptionsInstrumentedTest#duplicateQualityLabelsEnqueueTheSelectedOriginalChoiceId` with Compose's internal `IllegalStateException: Must run runDetachLifecycle() once after runAttachLifecycle() and before markAsDetached()`, and passed on the automatic rerun (same commit). The change under test did not touch that code, and the class passed on an API 29 emulator before it; CLAUDE.md already documents intermittent Compose failures in bulk runs. Only worth chasing if it recurs.

### 2. Known gaps in the player-recreation work

- Subtitle selection and fullscreen are saved and restored but have no recreation test (only audio does).
- The restored play/pause state comes from the last value the 250 ms UI ticker saw. I suspect a recreation during buffering could resume paused, but I did not test that.

### 3. Optional, not requested yet

- **YouTube downloads work again (2026-12-23, `fee170f` and `ab9ff10`, CI 11/11 on `ab9ff10`).** The `android` client got no direct URLs for almost any video, so the owner asked us to follow yt-dlp. The core (`core/src/youtube_source.rs`) now asks the Innertube player endpoint as the `visionos` client with the `VISITOR_DATA` from the watch page, then falls back to the old Android request. Checked live: Gangnam Style (`9bZkp7q19f0`), a 23-language dubbed video (`6C-xmYnZ_Rc`) and Rick Astley now resolve, and a 720p video plus audio downloaded byte-exact through the real downloader with the full length. Details, risks and the superseded decision are in the 2026-12-23 update of `docs/YOUTUBE_STREAMING_ONLY_DECISION_BRIEF_2026-12-13.md`. Three things to know:
  - YouTube throttles long requests, so the downloader fetches known-size assets over 1 MiB in bounded 10 MiB `Range` requests (`core/src/download/chunked.rs`; 3 s instead of 127 s for 38 MB). A server that ignores `Range` is served by the ordinary transfer from the first response, with no extra request; the Android fixture servers are one-shot and depend on that. A leftover partial without validators is discarded and refetched, so a chunked download that is interrupted starts again.
  - A dubbed video offers only its original (default) audio track. Offering the other languages for download would need a core change (several audio assets per plan) and an Add-screen choice; it is possible now but not built or requested.
  - This client identity can stop working whenever YouTube changes. `youtube-live-smoke.yml` (manual, needs a `video_id`) is the quick check; it passed on `1f78611` with `dQw4w9WgXcQ` before this change and has not been re-run since. The legal/policy gate is still human-only and the owner has not recorded a decision on whether this identity is acceptable for public release.
- **Checked on the A54 on 2026-12-23, build `ab9ff10` (owner OK'd the phone): real YouTube downloads through the app.** Add, Analyze, pick a quality, Download, then play from the Library, on Wi-Fi with the "Wi-Fi only · 2 concurrent" setting.
  - Gangnam Style (`9bZkp7q19f0`), 720p: Analyze showed 1080p/720p/480p/360p and a Korean auto-subtitle. The files landed byte-exact (video 33,812,907 bytes, audio 3,990,497, a subtitles folder, no leftover `.partial`), 4:12, about a minute end to end. It played offline with picture and subtitles, kept playing after a seek to 3:41 (past the old one-minute cut-off), and the buffer covered the full 252.2 s. I removed it afterwards through the Library's Remove action.
  - Dubbed video (`6C-xmYnZ_Rc`, "Drive Around Earth In Lamborghini, Keep It!", 49:39, 23 audio languages), 720p (436 MB offered; 2160p would have been 6.1 GB): video 435,879,730 bytes, audio 48,160,402, an Arabic subtitle file. Pulled the audio to the laptop: Opus, tagged `eng`, 2979.1 s, so the original track was kept. It played offline, kept playing after a seek to 43:14, and the Audio control read "Audio: English" (one track, so nothing to switch). This one is **still in the A54's Library** (485 MB) unless the owner has removed it. It downloaded at roughly 13 MB/s.
  - Only the on-screen state and the player's session state were observed; nobody listened to the audio.
  - Phone mishap worth knowing: Samsung's keyboard clipboard panel can open over the app, and coordinate taps then land on its items and paste the owner's clipboard entries into the Add field (nothing was sent anywhere; cleared). Close the keyboard with Back before tapping, check `mInputShown=false` in `dumpsys input_method`, and note that the Add field keeps its previous link, so use "Clear link" before typing a new one.
- **Local file import was started and parked.** After the owner chose it (while YouTube looked impossible), `core/src/local_import.rs` was written (format detection by magic bytes, hashing, move to `items/<id>/`, duplicate guard, promotion through `promote_completed`). It is untracked, not in `lib.rs`, has no tests, no FFI service, no Android picker and no ADR. Either finish it (ADR 0008 first, since ADR 0007 lists file import as out of scope; it also needs `LibraryStore::find_by_source`, which does not exist) or delete the file.
- More Kotlin JVM tests. `a4b562e` added 17 for the small pure functions that had none (`SupportedUrlPolicy.singleSupportedUrlFromText`, `safeUiMessage`, `startupReconciliationDiagnostic`, `WaitingDownloadRecovery.waitingJobIds`, `DownloadConnectivityGatePolicy`); each was checked against a deliberate break of the rule. A search for untested pure functions now finds almost nothing, so what remains is composable screen code and Android wrappers, which need device or Robolectric-style tests. JVM line coverage was 36% at `39e2fe7` and has not been re-measured since.
- `AddScreen` (238 lines) and `LibraryScreen` (216) are still longish because their handlers are local functions sharing screen state. Going further would need state-holder classes; my view was that it isn't worth it.
- `ProductionComposeBehaviorTest#paste_button_reads_clipboard_into_add_input` failed once on an API 36 emulator and then passed on every rerun; Paste works on the A54. Probably a flake, only worth revisiting if it recurs.

### 4. Needs the owner

- COV-408 checks that were never run: Bluetooth media controls, a real incoming phone call, and a person's UI walkthrough on the A54.
- The A54's Library also holds the 485 MB dubbed-video download from the 2026-12-23 check (remove it from the Library's More actions menu if the space is wanted). The A54's Downloads screen shows 8 stale test records (two `tone90`, five `Retry Walk`, one canceled) from before the Remove fix (`28c050b`), plus `a54-playback-check`, which belongs to another session. Finished rows have no Remove button and the Library no longer lists them, so only clearing app storage (`pm clear`) removes them; that would also delete `a54-playback-check` and reset settings. **The owner decided on 2026-12-23 to leave them.**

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
- **Emulators:** the only AVD on this machine is `a54like36` (API 36, port 5560), which another session uses: leave it alone. The `ci29` (API 29) and `readme36` (API 36) emulators I used were deleted on 2026-12-15 to free disk space, and the API 29 system image was uninstalled. To run device tests on API 29 again, install it and create an AVD:

  ```sh
  export PATH=$HOME/Android/Sdk/cmdline-tools/latest/bin:$PATH
  sdkmanager "system-images;android-29;default;x86_64"
  avdmanager create avd -n ci29 -k "system-images;android-29;default;x86_64"
  ```

  CI's API compatibility matrix still covers API 29 either way. Disk space on `/home` was tight (about 92% used), so check `df -h /home` before downloading images.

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
