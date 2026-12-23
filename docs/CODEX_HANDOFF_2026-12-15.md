# Handoff to Codex — 2026-12-15

Written by Claude Code on 2026-12-15 and updated after the audio-track fix landed: `master` = `1f78611` plus this document (updated 2026-12-23). This is a snapshot: check `git log` and CI before relying on it.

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

- **Choosing between several languages of one YouTube video: not feasible today, so not built (owner asked for it on 2026-12-23; I investigated and stopped).** Checked live from this machine on 2026-12-23 with the same Innertube ANDROID request the core sends (`core/src/youtube_source.rs`): of 32 recent videos from 8 channels (14 of them with several audio languages, up to 53 for one creator) **none had a single format with a direct `url`**, audio or video, single-language videos included. YouTube answered with `serverAbrStreamingUrl` only, which the core reports as `youtube.streaming_only` (`NoCompatibleFormat`, shown as "isn't available in a downloadable format right now"). The per-language tracks are listed (`audioTrack` with `id` such as `es.3`, `displayName`, `audioIsDefault`, one entry per bitrate, `xtags` carrying `lang`), but only behind that streaming-only endpoint. The ANDROID_VR, IOS, TVHTML5, ANDROID_MUSIC and MWEB clients were blocked, sign-in gated or returned nothing for the same video (a bot check), so there is no other client to fall back on. The only video that downloaded in the sample set was `dQw4w9WgXcQ`, which exposes exactly one direct URL (the legacy combined itag 18, 360p); `9bZkp7q19f0` and `kJQP7kiw5Fk` had none. Consequences: (1) **YouTube downloads in this app currently work only for the minority of videos that still expose the legacy combined stream**; whether that is recent or already known to the owner is not recorded anywhere, and the live smoke workflow (`youtube-live-smoke.yml`) is only as good as the video ID it is given: it is manual-only (`workflow_dispatch`, required `video_id`) and had never run until 2026-12-23, when one dispatch with `dQw4w9WgXcQ` on a GitHub-hosted runner passed at the exact commit `1f78611` (run `51422236208`, `live_youtube_resolves_real_metadata_and_formats` ok), so YouTube does not block GitHub's runners for that video. The same test fails with `youtube.streaming_only` for a multi-language video such as `6C-xmYnZ_Rc` (run locally, not dispatched), so a green run means only that the chosen video still exposes the legacy combined stream. (2) Multi-language download would first need the streaming protocol (SABR/UMP, probably with proof-of-origin tokens; not verified) implemented in the core. That is large, fragile and a policy question for the owner, and I advised against it. (3) If it is ever pursued, the pieces on the app side are: the core's `FfiAudioChoice` and `audio_format_id: Option<&str>` through `download_plan_with_options` would need to become a list, `ffi_library_playback.rs` exposes only the first audio asset, the Add screen's audio choice is single-select, and the player already lists several tracks found in the media (`61595a0`) and could build `LocalAudioTrack` entries from several persisted audio files. Options the owner was offered: record this and stop (chosen), build the multi-audio pipeline anyway for sources that do offer several direct audio links (fixture-tested only), or research the streaming protocol (no code until decided).
- More Kotlin JVM tests. `a4b562e` added 17 for the small pure functions that had none (`SupportedUrlPolicy.singleSupportedUrlFromText`, `safeUiMessage`, `startupReconciliationDiagnostic`, `WaitingDownloadRecovery.waitingJobIds`, `DownloadConnectivityGatePolicy`); each was checked against a deliberate break of the rule. A search for untested pure functions now finds almost nothing, so what remains is composable screen code and Android wrappers, which need device or Robolectric-style tests. JVM line coverage was 36% at `39e2fe7` and has not been re-measured since.
- `AddScreen` (238 lines) and `LibraryScreen` (216) are still longish because their handlers are local functions sharing screen state. Going further would need state-holder classes; my view was that it isn't worth it.
- `ProductionComposeBehaviorTest#paste_button_reads_clipboard_into_add_input` failed once on an API 36 emulator and then passed on every rerun; Paste works on the A54. Probably a flake, only worth revisiting if it recurs.

### 4. Needs the owner

- COV-408 checks that were never run: Bluetooth media controls, a real incoming phone call, and a person's UI walkthrough on the A54.
- The A54's Downloads screen shows 8 stale test records (two `tone90`, five `Retry Walk`, one canceled) from before the Remove fix (`28c050b`), plus `a54-playback-check`, which belongs to another session. Finished rows have no Remove button and the Library no longer lists them, so only clearing app storage (`pm clear`) removes them; that would also delete `a54-playback-check` and reset settings. **The owner decided on 2026-12-23 to leave them.**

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
