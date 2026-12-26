# Handoff: 2026-12-24

Written by Claude Code on 2026-12-24. It is a snapshot: run `git log` and check CI before relying on it. The earlier handoff is `docs/HANDOFF_2026-12-23_SESSION_END.md`.

**Parts of this handoff are wrong or out of date. Read "Correction, 2026-12-25" at the end with it.**

## Where we are

- The whole app is rebuilt in the "Marquee" look with Glass buttons (`docs/UI_UX_SPEC_2026-12-23.md`, section 7), and several audio languages per video work end to end in the core and the app (`docs/adr/0008-multiple-audio-languages.md`).
- **Nothing from 2026-12-24 is pushed.** Local `master` is far ahead of `origin/master`; run `git log origin/master..master` for the list. CI has not seen any of it.
- **The golden screenshots are pinned** from two identical runs on the local `ci29` emulator, reviewed by the owner on 2026-12-24. CI's emulator has rendered slightly differently before: if its golden lane fails, show the owner CI's screenshots before adding a second hash.

## What was built on 2026-12-24

| Area | What |
|---|---|
| Design | UI/UX spec, ADR 0008, the Marquee direction with Glass buttons chosen by the owner from mockups. American English throughout. |
| Core | Audio tracks kept at analysis; extra languages planned, downloaded, failed and retried per language; add and remove a language later; schema version 2 with track names. |
| App, data | Audio languages through Add, Downloads and playback; Material 3 pinned at 1.5.0; Espresso updated for Android 17. |
| App, screens | Library with Video details, Rename, Remove, Audio languages and Recovery; Add with Quality, Audio languages and Subtitles pages; Downloads; Settings with five pages and Diagnostics; the portrait Player; one shared Glass button surface; the Marquee navigation bar. |
| Fixes | The download service no longer stops while a newer start is pending. The playback service answers a foreground start when nothing is loaded. An unavailable video has its own message. |
| Tests | Safe playback-service stop between tests; steadier seek and fullscreen tests; notification permission granted by the tests that need it. |

## Verified, and on what

- JVM unit tests (575), lint (0 errors) and the Python governance tests pass on the combined code.
- Every instrumented class except the goldens, one class per fresh install, passed on the A54 (Android 17), the API 29 emulator and the API 36 emulator before the final cleanup commits. See the session's last messages or rerun for the state after them.
- The Rust suite was last run by the agent that wrote the core changes (468 tests), not since.
- Added late on 2026-12-24: device tests for Diagnostics, audio languages on a real Library video and Settings at 1.3x text (in the base smoke list); a fix for the Diagnostics list jumping when a second video is opened; the `fixture-sources` core feature for testing a successful "add a language" (see ADR 0008; not in CI).
- The Player's first frame was about one second slower than before the rebuild on the API 36 emulator's software renderer, all of it in drawing. On the A54 (debug build, 8 to 16 fresh-process samples per side) the gap is small: about 490 ms against 440 ms on a normal first open, and about 900 ms against 760 ms on the first open after an install. No single drawing effect accounts for much of it, so nothing was changed. A release build was not measured.
- Not verified: anything in CI, TalkBack, the real system font size setting, a real download with several languages, live YouTube.

## What still needs to be done

1. **Goldens:** done locally (see above); watch CI's golden lane after the push.
2. **Push**, with the owner's go-ahead, then watch all CI workflows.
3. **Owner checks by hand on the A54:** the behavior changes listed in the spec's section 7, the pause when switching audio language, and the hardware sign-offs that were already open.
4. **Open decisions:** see the spec's section 8 and ADR 0008's open points (audio export, the long-dub ending, a note in ADR 0005 for the 2.0x scrolling rule).
5. **Known gaps:** listed in the spec's section 7.

## Environment notes

- Scratch files go in the repo's gitignored `tmp/`, never `/tmp` (a small separate partition). Set `TMPDIR` and `-Djava.io.tmpdir` for Gradle and `ANDROID_TMP` for emulators.
- AVDs: `ci29` (API 29, the only one goldens match) and `a54like36` (API 36). `scripts/run_instrumentation_class.py` needs `adb` on `PATH`.
- The A54 (`R5CW31AX4FL`) is the owner's phone and is shared with other sessions: ask before using it, pin `ANDROID_SERIAL`, and never touch other apps or files on it.
- Android builds need the Rust libraries for both ABIs first (NDK 30 variables from `ci.yml`).
- Design mockups: `tmp/ui-mockups/` holds the generators; the canvas is a private artifact of the owner's.

## Correction, 2026-12-25

The text above is left as written on 2026-12-24. GitHub results below were read with `gh`; times are UTC.

### The push

- "Nothing from 2026-12-24 is pushed" and "CI has not seen any of it" are out of date. `master` was pushed twice on 2026-12-25: up to `b4b1c08` (workflow runs created at 12:03:39), then `096078c`, which adds one documentation commit (runs created at 12:10:54).
- As of this correction, `origin/master` is `096078c`. Local `master` is `2be0269` (`git rev-parse --short master`), 56 commits further on, and none of those 56 is pushed. CI has not run on them.

### What had been tested, and on which revision

- "The Rust suite was last run by the agent that wrote the core changes (468 tests), not since" is out of date. CI's "Rust fmt clippy test" job ran `cargo test --workspace --all-features` on both `b4b1c08` and `096078c`: 472 passed, 0 failed, 1 ignored on each.
- The device runs listed under "Verified, and on what" name no core revision. The Android core libraries are built by a separate cargo step, and Gradle packages what it finds under `target/<abi>/debug`. The revision of the libraries used in those runs was not recorded, and this correction cannot establish it. Do not read those runs as evidence about the core at any particular commit.
- Between the commit that added this handoff (`93d7ece`) and `b4b1c08`, the only change under `core/` is the test-only `fixture-sources` source (`9edb47f`).
- The runner used for those device runs (`scripts/run_instrumentation_class.py`) uninstalls the app after each class. On a phone that deletes the app's Library. Later phone runs must use `scripts/run_a54_acceptance.sh`, which installs a copy under a separate application id.
- This handoff calls the A54 "Android 17". Records dated 2026-12-23 and earlier call it Android 16 (API 36). The phone was not re-checked for this correction.

### CI results for `b4b1c08`

| Workflow | Run | Result |
|---|---|---|
| CI | 51782069774 | First attempt **canceled** by the next push (`cancel-in-progress` per ref): the "Android lint unit build" job was canceled at 12:11:11; the other three jobs had passed. A manual rerun of that job (second attempt, 20:25:07 to 20:34:22) succeeded. |
| Android smoke | 51782069709 | success |
| Android API compatibility matrix | 51782069707 | success |
| Android cold start | 51782069736 | success |
| Android FGS timeout | 51782069710 | success |
| Android instrumentation coverage (report only) | 51782069701 | success |
| Android real network E2E | 51782069719 | success |
| CI evidence | 51782069864 | success |
| Deterministic E2E fixture | 51782069727 | success |
| Rust coverage (report only) | 51782069754 | success |
| Supply chain | 51782069712 | success |

### CI results for `096078c`

| Workflow | Run | Result |
|---|---|---|
| Android smoke | 51782949885 | **failure** (below) |
| CI | 51782949844 | success |
| Android API compatibility matrix | 51782949822 | success |
| Android cold start | 51782949842 | success |
| Android FGS timeout | 51782949907 | success |
| Android instrumentation coverage (report only) | 51782949872 | success |
| Android real network E2E | 51782949864 | success |
| CI evidence | 51782949859 | success |
| Deterministic E2E fixture | 51782949871 | success |
| Rust coverage (report only) | 51782949874 | success |
| Supply chain | 51782949853 | success |

### The golden failure

- 12 of 20 comparisons in `ProductionComposeGoldenTest` differed: `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `large_font_settings`, `library_populated_dark`, `add_resolved_dark`, `downloads_active_dark`, `downloads_failure_dark`, `settings_hub_dark`. The same code had passed all 20 on `b4b1c08`.
- The log exporter stopped after six images. Those six (`add_invalid`, `add_resolved`, `add_resolved_dark`, `downloads_active_dark`, `download_setup`, `downloads_failure`) differ from the approved ones in 24 pixels in all, each off by 1/255, on antialiased rounded edges and the background gradient, none on text. The other six are known only by their digests.
- The passing runner was in Azure `westus3`; the failing one was in AWS `us-west-2`.
- About 40 local fresh emulator boots under varied conditions never reproduced it (API 29 emulator).
- **The cause is not established.** The leading hypothesis, unproven, is that the host CPU changes the rounding of the software renderer.
- The working files of this comparison are untracked, under `tmp/golden-evidence/` and `tmp/golden-drift/` in the owner's checkout.

