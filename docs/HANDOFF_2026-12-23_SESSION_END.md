# Handoff: end of session, 2026-12-23

Written by Claude Code at the end of the 2026-12-23 session, when the owner stopped for now. It is a snapshot: run `git log` and check CI before relying on it. It does not replace `docs/CODEX_HANDOFF_2026-12-15.md`, which holds the longer history, the devices notes and the "how we work" rules; read both. Where they differ, this file is newer.

## Where we are

- `master` is at `a00eb8a` plus this document (docs only). Working tree is clean apart from one untracked file, `core/src/local_import.rs`, an unfinished draft of a feature the owner decided on 2026-12-23 not to build (see "Local file import" below). `origin/master` matches.
- The last commit with code changes is `ab9ff10`. CI was green, 11 of 11 workflows, on that commit. The commits after it are documentation, which starts no CI runs.
- `docs/TEST_COVERAGE_EXPANSION_TODO_2026-11-19.md` is 62/62. Nothing in it is open.
- No emulator or device test run is in progress. The Samsung A54 (`R5CW31AX4FL`) is connected and was released at the end of the session; **ask the owner before using it**. The only AVD on this machine is `a54like36`, which another session uses.

### What shipped this session

| Commit | What |
|---|---|
| `61595a0` | The player's Audio control offers the audio tracks inside the playing file. Checked on the A54 with a two-audio-track file. |
| `ec913ba` | Downloaded YouTube subtitles now display (the core asks for WebVTT). |
| `b3d911a` | An unavailable video gets a clear message instead of a generic failure. |
| `a4b562e` | 17 more Kotlin JVM unit tests. |
| `fee170f`, `ab9ff10` | **YouTube downloads work again.** The core asks YouTube's player endpoint as the `visionos` client (yt-dlp's default) using the anonymous visitor id from the watch page. Dubbed videos keep their original audio. Known-size media is fetched in bounded 10 MiB `Range` requests, because YouTube throttles long requests to about 250 KB/s. A server that ignores `Range` is served by the ordinary transfer from the first response. |
| `067c147` and later | Docs: the 2026-12-13 decision brief has a 2026-12-23 update, ADR 0007's status line points to it, and the Codex handoff is current. |

### YouTube, in one paragraph

Before `fee170f` almost no video had a direct download link (`youtube.streaming_only`). The owner asked us to follow yt-dlp, and the `visionos` client works: it needs only the video id and the visitor id from the watch page, with no proof-of-origin token or JavaScript. Checked live: Gangnam Style and a 49-minute, 23-language video both downloaded in the real app on the A54, byte-exact, and played offline well past the old one-minute cut-off. Details and the superseded 2026-12-13 decision are in `docs/YOUTUBE_STREAMING_ONLY_DECISION_BRIEF_2026-12-13.md`. **Risk:** this is an undocumented client identity that YouTube can stop answering without warning, as it did to the `android` client. **Gate:** the legal/policy release gate is still human-only, and the owner has not recorded whether this identity is acceptable for a public release.

### Current A54 state

Build `ab9ff10` is installed. The Library holds only `a54-playback-check` (not ours). The Downloads screen shows 8 old test records, which the owner decided to leave. Both YouTube test downloads were removed afterwards. Dark mode is on.

### Environment notes for the next session

- Android builds need the Rust libraries for both ABIs first, built with the NDK 30 variables from `ci.yml` (`ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/30.0.16248370` plus the `CARGO_TARGET_*_LINKER`, `CC_*` and `AR_*` variables), not the NDK 28.2 default in `~/.bashrc`. Leave NDK 28.2 and `~/.bashrc` alone.
- `/home` has about 30 GB free (93% used). This project is about 1.3 GB; the large directories belong to other projects and were not touched.
- Scratch files live in the gitignored `tmp/`. It holds CI logs, `tmp/ui.py` (adb UI helper), `tmp/watch_ci.sh <sha>` (CI watcher) and `tmp/ml/` (three small YouTube test scripts). Leave `tmp/shots`, `tmp/av` and `tmp/a54-playback.*` alone; their ownership is unknown.
- On the A54, Samsung's keyboard clipboard panel can open over the app, and coordinate taps then paste the owner's clipboard into the Add field. Close the keyboard with Back, check `mInputShown=false` in `dumpsys input_method`, and press "Clear link" before typing, because the Add field keeps the previous link.

## What still needs to be done, with estimates

Estimates are my working time for one person, not calendar time. They assume the code behaves as it did today. Each push costs a CI cycle of about 15 minutes, and a failed cycle costs another (one did this session). Items marked **owner** need the owner's hands or decision, so I cannot give a working-time estimate for those.

### 1. Quick items

| Task | ETA |
|---|---|
| Re-run `youtube-live-smoke.yml` on GitHub (manual dispatch, one `video_id` each) for `dQw4w9WgXcQ` and `9bZkp7q19f0`, and record the run ids. Only the first has run, and before the change. | 10 min |
| Delete the untracked `core/src/local_import.rs` (the owner decided not to build local import; it is not in git, so deleting it cannot be undone). | 5 min |
| Tidy `tmp/` (old CI logs, scripts, screenshots). | 10 min |
| **Owner:** record whether the `visionos` client identity is acceptable for a public release, then note it in the decision brief and `docs/LEGAL_POLICY_RELEASE_GATE.md`. | 15 min of mine after the decision |
| Merge the two handoff files into one current document. | 30 min |

### 2. Local file import: dropped

The owner decided on 2026-12-23 that it is not needed now that YouTube downloads work again ("Since the YouTube download is working now, we probably don't need this"). It would have let the owner pick a video or audio file on the phone and add it to the Library like a download; it was chosen on the same day, while YouTube still looked impossible. Nothing of it was built beyond a 416-line draft, `core/src/local_import.rs`, which is untracked, not in `lib.rs` and has no tests. **Delete it** (5 min, in section 1). If the idea comes back, ADR 0007 lists file import as out of scope and says it needs its own decision (it would need its own ADR; 0008 is now proposed for the multi-audio plan below), and the work was estimated at about 19 hours, roughly 3 working days: a `LibraryStore::find_by_source` lookup, the core import and its tests, an FFI service, an Android document picker and gateway, an Add-screen button (golden screenshots, owner review), instrumentation tests and CI.

### 3. Wanted: choose the dubbed language of a YouTube download

The owner wants to keep this (2026-12-23) and said it should have been planned from the start: the download pipeline was built around one video file plus at most one audio file (`DownloadPlan`, the Add screen, and the player's `MergingMediaSource` of one video and one audio file), so the change touches all three. Today a dubbed video downloads only its original audio (the parser drops the other language tracks in `is_alternate_audio_track`, `core/src/youtube_source/parse.rs`). Each extra language costs about 48 MB per 50 minutes of video.

**Plan first, then build** (the owner has not yet approved a scope; nothing is started):

1. **Spike on the player, 1 to 2 h.** Can Media3 merge one video file with several separate audio files and expose them as switchable tracks? This is the least certain part; if it cannot, the design changes. Needs an emulator (API 36 image; the old `ci29`/`readme36` AVDs were deleted).
2. **Written plan, about 1 h:** ADR 0008 plus a checklist. Covers the plan's data model (several audio assets), per-language storage layout, the Add-screen control, player switching, storage and Wi-Fi-only rules, and tests.
3. **Build in stages that each leave the app working:** core and plan, then the Add screen, then the player.

**Scope decision needed from the owner:**

| Variant | What you get | ETA |
|---|---|---|
| One language, replacing the original | Pick one language to download; no player change; no switching later without a redownload | about 1 day |
| Several languages, switchable in the player (recommended, with the one-language case as its first stage) | Tick the languages you want and switch while watching | about 2 working days |

Breakdown of the full version, in hours: core 6 to 8 (parser keeps each track's language and name, the plan names which audio to fetch, storage layout, generated Kotlin bindings, tests); Add screen 4 to 5 (a portrait, no-scroll language control, its state, the request); player 3 to 4 (merging more than one audio source); tests, screenshots and CI 3 to 4. That is 16 to 21 h. The earlier "3 days" in this file was padded for a failed CI cycle and waiting on the owner's screenshot review; 2 days of work, about 3 on the calendar. The Add-screen change alters the golden screenshots, so the owner reviews them before any hash is pinned.

### 4. Wanted: save a video's audio as a file (MP3 or M4A)

New request from the owner (2026-12-23). Nothing is decided or started. Questions to settle first:

- **Must it be MP3?** The audio in a YouTube download is Opus or AAC, never MP3, so a real MP3 means decoding and re-encoding. Android has no built-in MP3 encoder: one has to be bundled (LAME is the usual choice and is LGPL, which touches the project's Apache-2.0 licensing and the human-only release gate). An `.m4a` copy of the AAC audio needs no re-encoding and is lossless; Opus-only videos would still need a transcode or would save as `.webm`/`.opus`.
- **Where does it start?** A button on a video already in the Library (extract its audio), and possibly an "audio only" choice when adding a link, which would also save downloading the video.
- **Where does it go?** The phone's Music folder through MediaStore (other apps see it; no storage permission is needed on current Android), or only into this app's Library as an audio item.

| Variant | ETA |
|---|---|
| `.m4a` (copy of the existing audio) | about 1 day |
| True MP3 (decode, bundle an encoder, licensing review) | 2 to 3 days |

It adds a control to the Library or Add screens, so build it after the UI revamp (see the order below).

### 5. Wanted: UI revamp

New request from the owner (2026-12-23): the UI is functional but very generic and lacks style. This is a design problem before it is a code problem, so it starts with design, not implementation. Nothing is started. Needs the owner's input on the look: apps they like, dark or light first, playful or calm.

1. **Design round, half a day to a day:** palette, typography, shape and icon language, and a few mocked-up screens for the owner to choose from.
2. **Implementation, 4 to 6 days:** the theme, then Library, Downloads, Add, Player and Settings. The portrait-only rules (ADR 0005) and the Player fullscreen exception (ADR 0006) still apply: no scrolling controls outside the Library and Downloads lists.
3. **Review:** every golden screenshot changes (`ProductionComposeGoldenTest`). The owner reviews the new screenshots before any hash is pinned, and the repo's CI must not modify test source.

About 1 to 1.5 weeks in total, with the owner's review time on top.

### 6. Optional: robustness of the YouTube path

| Task | ETA |
|---|---|
| Resume an interrupted chunked download instead of restarting (the ranged path records no validators, so a leftover partial is discarded) | 0.5 to 1 day |
| A scheduled run of the live smoke workflow so a breakage is noticed (needs the owner's OK, since live YouTube tests belong only in that workflow) | 1 h |
| Re-measure Kotlin JVM coverage (36% at `39e2fe7`) and add tests where cheap | 2 to 4 h |

### 7. Owner-only

| Task | ETA |
|---|---|
| COV-408 checks never run: Bluetooth media controls, a real incoming phone call, a person's UI walkthrough on the A54 | about 1 h of the owner's time; 30 min of mine to record the evidence afterwards |
| The 8 old Downloads records on the A54: left on purpose. Clearing them means wiping the app's data, which also deletes `a54-playback-check` and resets settings. | 5 min if the owner changes their mind |

### Order I would take

1. Re-run the live smoke workflow (10 min). It confirms the new client from GitHub's runners.
2. Delete `tmp/` clutter (10 min). The parked draft is already deleted.
3. Get the owner's decisions: the release gate, the scope of the language choice, and the MP3 questions.
4. **UI revamp first** (at least the design system and the main screens). The language picker and the audio-export button both add controls to screens the revamp redoes; building them first means designing each screen twice and reviewing the golden screenshots twice.
5. The player spike for multi-audio can run in parallel with the design round, since it touches no screens.
6. Then the dubbed-language choice and the audio export, built on the new design.
7. Section 6 is optional and can slot in anywhere.

## Standing rules (unchanged)

- Ask before each commit and push; a yes to a question that names the commit covers both. Conventional commits, lowercase scope, straight to `master`, no `Co-Authored-By` trailer (a global hook rejects it). Run `cargo fmt --all` first.
- Never pin golden screenshot hashes without the owner's review.
- Live YouTube use needs the owner's OK each time. The A54 is shared: ask first, pin `ANDROID_SERIAL`, never enter the PIN or grant permissions, never kill or restart the shared adb server.
- Check a COV item only with evidence naming the production code, the test, the SHA and the CI run id.
- Keep Android lifecycle, UI and Media3 code out of the Rust core; provider-specific extraction stays behind `MediaSource`.
- UI is portrait-only (ADR 0005); only the Library and Downloads lists may scroll.
