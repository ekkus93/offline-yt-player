# TODO · UI and audio follow-up

2026-12-26 · [Specification](UI_AND_AUDIO_REVIEW_FOLLOWUP_SPEC_2026-12-26.md) · [Prior checklist](UI_AND_AUDIO_REVIEW_FIXES_TODO_2026-12-25.md)

Each entry starts open. Record the commit, environment, result and evidence for each acceptance check. FIX references preserve the earlier task numbers. Link reusable evidence and leave unresolved checks open.

## 1. Protect offline files

- [ ] **NEXT-01 · R1** Add the French, Spanish and German regression to AudioLanguageChangesTest. Reproduce acknowledgment, loss and false removal eligibility before changing the predicate.
- [ ] **NEXT-02 · R1** Persist dependencies through dismissal and restart. Require every replacement to be playable before offering and committing removal. Test legacy entries, failure, loss during confirmation and retry.
- [ ] **NEXT-03 · R2** Add worker tests restoring healthy audio before execution and during publication. Assert zero media requests when already healthy at worker start and byte preservation in both cases.
- [ ] **NEXT-04 · R2** Guard fetch and commit against changed targets. Test damaged-file replacement, concurrent deletion, unsafe paths, cancellation, duplicate repair and restart. Verify queue cleanup and sibling integrity.
- [ ] **NEXT-05 · R3** Persist item-scoped labels and migrate unknown names safely. Test shared IDs across two videos, reverse order, stored subsets, cold restore and deletion on every named surface.
- [ ] **NEXT-06 · R4** Make the entire warning and actions accessible. Exercise long lists, large fonts, final-row reachability, cancellation, changed dependencies and exact confirmed IDs. Check shared subtitle UI.
- [ ] **NEXT-07 · FIX-06–08** Run the combined loopback Library flow through add, failed and successful replacement, loss, repair and removal. At every step assert manifest, disk, queue, remembered choice and actual offline playback. Include resolve, space and scheduling failures.
- [ ] **NEXT-08 · R5** Persist stream identity, handle legacy plans and reject substitutions. Run the expiry matrix in the spec and update ADR 0008.
- [ ] **NEXT-09 · FIX-31** Compare default and explicit alternate container plans with actual bytes. Carry accurate per-format sizes or mark uncertainty in row, footer and total. Cover unknowns, overflow, quality changes and free-space checks.
- [ ] **NEXT-43 · Bug** A hidden copy can outlive a kill in the instant after a language download finishes (spec, "Open bugs from the 2026-12-27 CI rounds"). Reproduce the kill window, establish which file survives and why startup reconciliation misses it, then make recovery or deletion reclaim it. Test that a killed completion leaves no orphan and that healthy siblings, the manifest and the queue are untouched.

## 2. CI, screenshots and UI evidence

- [ ] **NEXT-10 · FIX-14** Record inclusion decisions and measured per-class runtime for media-button start, foreground stop race, Player audio and collection screens. Link driver contracts and supported API executions.
- [ ] **NEXT-11 · FIX-18,20** Preserve the 20-pair baseline and 12 discrepancies with all available digests. Publish six recoverable comparisons and identify six missing images. Record clean boot settings, drift fixes and before, after and pixel diffs per reproduced case.
- [ ] **NEXT-12 · R6 · FIX-19** Bound log parsing and output, validate each case before allocation and run the full count and malformed-input matrix. Document subset recovery and verify tag-only artifact rules.
- [ ] **NEXT-13 · FIX-21** Individually omit and skip each of the four new language cases. Prove CI rejects each failure and requires named execution and paired exports.
- [ ] **NEXT-14 · FIX-22** Recover dated owner decisions for earlier pins. Obtain named visual approval or rejection for every changed and new case before further pinning. Flag missing historical approval explicitly.
- [ ] **NEXT-15 · FIX-23** Verify two independent green runs on the same corrected SHA, unchanged tracked tests and at least 24 distinct exact approved pairs.
- [ ] **NEXT-16 · FIX-24** Record owner decision on generic failures. Align UI spec, row policy, Details and tests for known errors and safe unclassified diagnostics.
- [ ] **NEXT-17 · FIX-30** Review all 18 Downloads badge captures across 1, 9 and 10+ failed downloads, three text scales and both themes. Verify icon, touch area and spoken count. Fix and regression-test overlap.
- [ ] **NEXT-44 · Bug** The German row never appeared in CI run 52186299545 at `ebf84e9` and no local round reproduced it (spec, "Open bugs from the 2026-12-27 CI rounds"). If CI fails this way again, the failure now reports what the page showed and what the fixture source was asked for (`5a2e65c`); use that to decide between a rare app bug and test timing, and record the conclusion here.

## 3. Phone and owner acceptance

Pin the agreed A54 serial for each authorized session. Record Android version, build and SHA. Obtain owner approval for each live YouTube operation. Keep automation and owner observations separate.

- [ ] **NEXT-18 · FIX-33** Run DiagnosticsPageInstrumentedTest on the A54 at a descendant of `eba6d0e`. Exercise a held response and successive taps. Record actual passes and skips.
- [ ] **NEXT-19 · FIX-34** At a descendant of `999a923`, verify the ordinary real-Library tests and the separate fixture-enabled successful-add method on the A54. Check the method status code even if the runner prints OK.
- [ ] **NEXT-20 · FIX-35** Measure the first rendered frame on matched A54 release builds. Report baseline and candidate SHAs, rendering setup, sample counts, raw timings, median and spread. Separate first install from ordinary fresh processes. Keep historical debug values labeled.
- [ ] **NEXT-21 · FIX-36** Owner: tap a list and grid item to open Video details, then use Continue on the featured item to resume directly.
- [ ] **NEXT-22 · FIX-37** Owner: inspect Quality, Audio languages and Subtitles pages, the summary and Back. Check the removal of the combined options card, format picker and source details.
- [ ] **NEXT-23 · FIX-38** Owner: verify speed in Details, completion text, storage, network and generic failure copy, and separate language rows.
- [ ] **NEXT-24 · FIX-39** Owner: verify marked adjacent choices, Back icon and Diagnostics under About.
- [ ] **NEXT-25 · FIX-40** Owner: verify local state, quality and size, total duration, subtitle controls and absence of the former CC overlay.
- [ ] **NEXT-26 · FIX-41** Owner: use a controlled damaged-library fixture to verify the wording, available actions and Add tab without risking the personal Library.
- [ ] **NEXT-27 · FIX-42** Owner: check unavailable, offline live and sign-in wording separately using controlled responses.
- [ ] **NEXT-28 · FIX-43** Owner: check the active highlight and the selected-only label at 2.0x with the other tabs still accessible.
- [ ] **NEXT-29 · FIX-44** Owner: switch while watching, then while paused. Record the visible hold, position, speed, subtitle selection and acceptance of the interruption.
- [ ] **NEXT-30 · FIX-45** Owner: with an approved live source, download several tracks, add one later and remove one. Verify offline playback and the surviving files. Record each step separately.
- [ ] **NEXT-31 · FIX-46** Owner: compare the marked original with the genuine original and default dub on an approved auto-dubbed video. Record mismatches and add a sanitized fixture for any parser correction.
- [ ] **NEXT-32 · FIX-47** Owner: complete TalkBack checks across the four tabs, subpages, recovery and Player. Verify focus return, distinct language labels, selection, locked reason, errors and confirmation. Include R3 labels and the last R4 warning entry.
- [ ] **NEXT-33 · FIX-48** Owner: use the phone's real large font settings. Check Settings, Downloads, Storage and About at 1.3x and larger, fixed actions, long lists and navigation. Restore the previous setting. Include the full R4 warning at 2×.
- [ ] **NEXT-34 · FIX-49** Owner: verify play, pause and seek from a paired Bluetooth device.
- [ ] **NEXT-35 · FIX-50** Owner: verify interruption and resumption around a real incoming call.
- [ ] **NEXT-36 · FIX-51** Owner: complete the earlier hardware walkthrough from Add to offline playback and record usability issues separately from the December acceptance exceptions.

## 4. Decisions and integrated verification

- [ ] **NEXT-37 · FIX-55** Record owner acceptance after FIX-44. Compare mixed-codec tail latency and phone measurements to ADR targets. Verify fallback, memory, subtitles, speed, position and play state.
- [ ] **NEXT-38 · FIX-56** Owner: decide whether corruption permits Retry recovery. Keep safe export, support and explicit reset. Align the mockup, action policy and recovery tests for corrupted, transient and unsupported-schema conditions.
- [ ] **NEXT-39 · FIX-58** Correct UI spec §7 with the phone's debug first-frame comparison and late device classes, exceptions and skips. Include release numbers only with FIX-35 evidence. Reconcile the accepted large-text amendment and later Glass direction.
- [ ] **NEXT-40 · FIX-59** Update ADR 0008 to close the obsolete mechanism spike and describe merged switching, reload comparison, owner decision and remaining phone and live-source limits.
- [ ] **NEXT-41 · FIX-60** Run the repository's Rust, lint, JVM, debug assembly and Python governance checks on the integrated revision. Exercise affected device classes one at a time with local fixtures. Record ignored tests, feature flags and failures explicitly. Include per-class timings and default versus fixture builds.
- [ ] **NEXT-42 · FIX-61** After an authorized push, record every workflow for the exact fix SHA, including job conclusions, method-level proof and screenshot evidence. Reconcile this list with the original 33 boxes. Document outstanding owner gates and any decision to defer a change. Map every job and rerun to the exact revision and link the earlier 61-task audit.

## 5. Session records

### 2026-12-30 · A54 acceptance (NEXT-18, NEXT-19)

Device: Samsung SM-A546E, serial `R5CW31AX4FL` (pinned on every command), Android 17, SDK 37, build `samsung/a54xnsxx/a54x:17/CP2A.260605.016/A546EXXUNGZJ5:user/release-keys` (`user`, screen awake). App: `com.ekkus.offlineytplayer.bench` debug builds at `29209572fd3e83a0402590fd7a87ba91be454a80` (a descendant of both `eba6d0e` and `999a923`), run through `scripts/run_a54_acceptance.sh`; the personal app and its Library were not touched. The owner had confirmed the phone was free.

- **NEXT-18 · done.** `DiagnosticsPageInstrumentedTest`: 16 passed, 0 skipped, 0 failed, in two independent fresh-install runs (`tmp/a54-acceptance/20261230T093312Z-default/` and `…/20261230T094039Z-default/`). The held-response and successive-tap methods (`detailsArrivingDuringAFlingDoNotStopIt`, `theLaterTapWinsWhenTheEarlierDetailsArriveFirst/Last`, `aTouchDragWhileLoadingIsKeptWhenTheDetailsArrive`, the two semantics-scroll methods) all passed on the phone.
- **NEXT-19 · done.** Real-Library classes at the same SHA: `LibraryAudioLanguagesRealLibraryInstrumentedTest` 11/11 in both runs; `LibrarySubtitlesRealLibraryInstrumentedTest` 4/5 in the first run and 5/5 in the rerun with the identical APKs (app sha256 `d4154a85…`, test sha256 `67f9f378…`). The single first-run failure, `thePlayerFollowsARemovalOfTheSubtitlesItWasShowing`, was a `ComposeTimeoutException` after 15 000 ms in `LibrarySubtitlesTestBase.awaitDetailsRow` (test line 127, the details row after a subtitle removal while the player session was alive). It did not reproduce on the rerun and the class had passed earlier on the API 29 emulator (`tmp/final-verification/android10-a/final-a10a/base/`, `failures="0"`); recorded as a one-off device timeout, not a reproducible app failure. Fixture half: `--fixture-core` run `tmp/a54-acceptance/20261230T094518Z-fixture/` (app sha256 `d63f3015…`, fixture marker verified in the APK): `LibraryAddAudioLanguageFixtureSourceInstrumentedTest` 4/4 and `LibraryAddSubtitlesFixtureSourceInstrumentedTest` 2/2, 0 skipped, 0 failed. Every method's status was checked from the result XML through `scripts/assert_android_smoke_execution.py`, not just the runner's OK.
- **NEXT-20 · done.** Matched release pair measured on the same A54 (serial `R5CW31AX4FL`, Android 17 SDK 37, `user` build `CP2A.260605.016`, 1080x2340 @ 450 dpi, 60 Hz, Mali-G68 GLES 3.2, window and animator scales 1.0, battery 86 %, thermal status 0, `dexopt verify/install` after each install): baseline `096078c7c72cbf992e8221a04c8ef1434542219a` (release sha256 `65487007…`) versus candidate `29209572fd3e83a0402590fd7a87ba91be454a80` (release sha256 `cac967e2…`), both `.bench` release APKs signed with the local debug keystore by `scripts/build_measurement_apks.sh`, default-feature debug-profile Rust libraries. `scripts/measure_first_frame.py`, 5 first-install + 15 fresh-process samples per session, one warm-up run discarded; player sessions seeded one half-watched video and tapped Continue; raw timings in `tmp/a54-session-2026-12-30/next20/{player,launch}-{baseline,candidate}.{json,log}` (2026-12-30 09:52–10:24 UTC).
  - **Player first rendered frame** (longest UI frame after the tap, FrameCompleted − IntendedVsync): baseline first-install median **426.5 ms** (399.1–552.1, IQR 12.6; raw 437 426 399 552 424), fresh median **128.5 ms** (122.5–138.5, IQR 7.1); candidate first-install median **294.5 ms** (275.1–394.4, IQR 13.4; raw 294 275 394 307 294), fresh median **131.5 ms** (122.0–142.5, IQR 4.4). The candidate is about 132 ms faster on the first frame after install; on ordinary fresh processes the two are within each other's spread (candidate IQR tighter).
  - **Launch** (`am start -W` cold TotalTime): baseline first-install median **695 ms** (567–1043, IQR 16.0), fresh median **484 ms** (421–640, IQR 74.5); candidate first-install median **690 ms** (583–910, IQR 163.0), fresh median **465 ms** (434–514, IQR 43.0). Comparable; the candidate's fresh spread is tighter.
  - Historical values stay labeled as debug and emulator: the UI spec §7 figure (Player first frame ≈ 3.7 s on the API 36 emulator's debug build vs 1.8 s before the rebuild) and the `tmp/final-timing/` emulator load figures at `8deeaec` are debug-build emulator measurements, not comparable with these release phone numbers. NEXT-39 may now cite these release numbers with this evidence.

### 2026-12-30 · Real-app install on the A54 (for the owner-hand checks)

At the owner's request, the real package was installed on the Samsung SM-A546E (serial `R5CW31AX4FL`, pinned) so the NEXT-21…36 hand checks can run against it. Release build of `30a0ea6` (`./gradlew --no-daemon assembleRelease`, no bench init script), package `com.ekkus.offlineytplayer`, versionName `0.1.1-dev`, versionCode 2, compileSdk 37. The project has no release signing config, so the APK was signed with the local debug keystore (`~/.android/debug.keystore`, `apksigner verify` OK); any future update to this package must use the same key, and this is not a distributable signature. Fresh install (`adb install`, `Success` in 1.3 s, 2026-12-30 ≈ 10:33 UTC); nothing was uninstalled or cleared — no previous install of this package was present on the phone, so the personal Library was not at risk and starts empty. Cold launch `Status: ok`, TotalTime 1394 ms; the first-launch notification-permission dialog was left for the owner to answer. APK kept at `tmp/a54-session-2026-12-30/real-app-signed.apk` (sha256 `54bbcaeb39f3528a…`, full digest in `tmp/a54-session-2026-12-30/`). Build log: `tmp/a54-session-2026-12-30/real-app-build.log`.
