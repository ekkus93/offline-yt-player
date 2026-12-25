# Handoff: 2026-12-24

Written by Claude Code on 2026-12-24. It is a snapshot: run `git log` and check CI before relying on it. The earlier handoff is `docs/HANDOFF_2026-12-23_SESSION_END.md`.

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
