# Handoff: end of session, 2026-12-23

Written by Claude Code at the end of the 2026-12-23 session, when the owner stopped for now. It is a snapshot: run `git log` and check CI before relying on it. It does not replace `docs/CODEX_HANDOFF_2026-12-15.md`, which holds the longer history, the devices notes and the "how we work" rules; read both. Where they differ, this file is newer.

## Where we are

- `master` is at `f7a525b` (docs only). Working tree is clean apart from one untracked file, `core/src/local_import.rs`, an unfinished draft of a feature the owner decided on 2026-12-23 not to build (see "Local file import" below). `origin/master` matches.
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

The owner decided on 2026-12-23 that it is not needed now that YouTube downloads work again ("Since the YouTube download is working now, we probably don't need this"). It would have let the owner pick a video or audio file on the phone and add it to the Library like a download; it was chosen on the same day, while YouTube still looked impossible. Nothing of it was built beyond a 416-line draft, `core/src/local_import.rs`, which is untracked, not in `lib.rs` and has no tests. **Delete it** (5 min, in section 1). If the idea comes back, ADR 0007 lists file import as out of scope and says it needs its own decision (ADR 0008), and the work was estimated at about 19 hours, roughly 3 working days: a `LibraryStore::find_by_source` lookup, the core import and its tests, an FFI service, an Android document picker and gateway, an Add-screen button (golden screenshots, owner review), instrumentation tests and CI.

### 3. Optional: choose the dubbed language of a YouTube download

Today a dubbed video downloads only its original audio. Offering the others needs the core to keep several audio tracks per plan, a choice on the Add screen (portrait, no scrolling, so a golden review), and a check that the player's existing track switching handles them. Each extra language costs about 48 MB per 50 minutes of video.

| Subtask | ETA |
|---|---|
| Core: keep all audio tracks, plan variants, tests | 1 day |
| Add-screen choice, goldens, owner review | 1 day |
| Player check, instrumentation test, CI, docs | 1 day |
| **Total** | about 3 days |

### 4. Optional: robustness of the YouTube path

| Task | ETA |
|---|---|
| Resume an interrupted chunked download instead of restarting (the ranged path records no validators, so a leftover partial is discarded) | 0.5 to 1 day |
| A scheduled run of the live smoke workflow so a breakage is noticed (needs the owner's OK, since live YouTube tests belong only in that workflow) | 1 h |
| Re-measure Kotlin JVM coverage (36% at `39e2fe7`) and add tests where cheap | 2 to 4 h |

### 5. Owner-only

| Task | ETA |
|---|---|
| COV-408 checks never run: Bluetooth media controls, a real incoming phone call, a person's UI walkthrough on the A54 | about 1 h of the owner's time; 30 min of mine to record the evidence afterwards |
| The 8 old Downloads records on the A54: left on purpose. Clearing them means wiping the app's data, which also deletes `a54-playback-check` and resets settings. | 5 min if the owner changes their mind |

### Order I would take

1. Re-run the live smoke workflow (10 min). It confirms the new client from GitHub's runners.
2. Delete the parked draft and tidy `tmp/` (15 min).
3. Get the owner's decision on the release gate and on whether the dubbed-language choice is wanted.
4. Do what they choose. Everything else in sections 3 and 4 is optional.

## Standing rules (unchanged)

- Ask before each commit and push; a yes to a question that names the commit covers both. Conventional commits, lowercase scope, straight to `master`, no `Co-Authored-By` trailer (a global hook rejects it). Run `cargo fmt --all` first.
- Never pin golden screenshot hashes without the owner's review.
- Live YouTube use needs the owner's OK each time. The A54 is shared: ask first, pin `ANDROID_SERIAL`, never enter the PIN or grant permissions, never kill or restart the shared adb server.
- Check a COV item only with evidence naming the production code, the test, the SHA and the CI run id.
- Keep Android lifecycle, UI and Media3 code out of the Rust core; provider-specific extraction stays behind `MediaSource`.
- UI is portrait-only (ADR 0005); only the Library and Downloads lists may scroll.
