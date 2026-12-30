# TODO: UI and audio languages review fixes

2026-12-25 · [Fix specification](UI_AND_AUDIO_REVIEW_FIXES_SPEC_2026-12-25.md) · [Original 33 items](TODO_UI_AND_AUDIO_LANGUAGES_2026-12-25.md)

All tasks start open. F1–F8 refer to the review findings in the spec. T numbers refer to the original checklist's source lines at `096078c`. Multiple tasks can address the same line. Close each task with a commit, test or decision, environment, result and evidence link. Record method names and skips for device runs. Keep historical results separate from reruns. Owner actions require the owner's evidence.

## 1. Protect offline audio

- [ ] **FIX-01 · F1 · T25, T56** Add a regression fixture that deletes just one registered extra file. Prove the original plays, the missing track remains manageable and the current add path rejects the stale entry.
- [ ] **FIX-02 · F1** Separate the Library's asset inventory from playable files. Show missing, inaccessible and pending tracks distinctly. Preserve path validation and original fallback. Verify offline browsing and a discontinued source offer.
- [ ] **FIX-03 · F1** Implement safe repair and stale-record removal in Rust and the Android gateway. Test a repeated request, active transfer, cancellation, failure, restart, concurrent deletion and unsafe paths. Confirm one repaired attachment, no video transfer and no change to healthy siblings.
- [ ] **FIX-04 · F4** Give original, note and extra rows separate saveable identities across UI, commands, Player and selection persistence. Round-trip `original` and `library-audio-note` through the fixture, selection restore and removal. Keep the original protected.
- [ ] **FIX-05 · F3 · T27** Use stable distinguishing names across Add, Library, Downloads, Player and the removal warning. Test same-name rows with equal and absent sizes, response reordering, a stored subset and accessible selection. Verify the removed ID and remaining file.
- [ ] **FIX-06 · F2 · T25** Separate deletion confirmation from a mixed replacement. Keep existing tracks until the replacement succeeds and the viewer explicitly confirms deletion. Test a failed resolve, insufficient space, a rejected schedule and one failure in a batch of two.
- [ ] **FIX-07 · F2 · T47** Give changes a lifecycle beyond LibraryAudioPage. Reconcile results by item and track across Back, refresh, rotation and restart. Verify that partial successes survive, failed operations can be retried, and a fast transfer leaves an accessible acknowledgment.
- [ ] **FIX-08 · F1–F4** Exercise the complete management flow on a real test Library with loopback media, including missing-file repair and a failed replacement. Verify the manifest, actual files, remembered choice, queue and selected playback track after each step.
- [ ] **FIX-09 · F7 · T27, T48** Show known original sizes beside the locked reason in Add and Library. Test unknown bytes, selection state, focus labels and totals, including one original counted once.

## 2. Make CI results auditable

- [ ] **FIX-10 · T17** Record the 11 outcomes for `b4b1c08`, including canceled CI run `51782069774`. Seek a successful same-SHA rerun for the missing Android job if available. Record any unavailable rerun and the successor's independent status. Do not claim all-green on a canceled SHA.
- [ ] **FIX-11 · F5 · T19** Require the two API 29 class-mode methods in the spec by name. Print passed, skipped and failed names and counts to the job log. Add Python cases for identity-only, skipped playback, stale/malformed XML, and the expected phase skips.
- [ ] **FIX-12 · F5 · T19** Verify the actual API 29 CI count against fresh method evidence. Confirm seed, verify and identity independently in the cold-start job and record API 36's allowed skips. Preserve any unknown historical count.
- [ ] **FIX-13 · T53** Build an isolated debug Android core with `--features fixture-sources` for the packaged ABIs. Execute LibraryAddAudioLanguageFixtureSourceInstrumentedTest by name. Fail on assumption skips. Verify the release guard rejects enabled libraries and normal jobs still use default libraries.
- [ ] **FIX-14 · T54** Record a smoke-list decision for each of PlaybackServiceMediaButtonStartInstrumentedTest, DownloadForegroundStopRaceInstrumentedTest, PlayerAudioLanguageInstrumentedTest and CollectionScreensInstrumentedTest. Measure runtime. For accepted additions, update the drivers and Python contracts and show an executed method on a supported API.
- [ ] **FIX-15 · T56** Add a host-driven test that saves a non-original choice, stops the process, checks that its PID changes and reopens offline. Verify the chosen file and position, removal and original fallback after a second restart.
- [ ] **FIX-16 · T57** Delay a Diagnostics response, drag the list and then release the response. Repeat with a semantics scroll. Ensure the requested viewport survives the new layout and stale callbacks. Keep the existing tap anchoring tests green.
- [ ] **FIX-17 · T57** Owner: repeat the delayed-loading scroll with TalkBack enabled on the A54. Record focus and visible row before and after the result arrives.

## 3. Restore trustworthy screenshots

- [ ] **FIX-18 · F8 · T18** Preserve the 20-pair pass on `b4b1c08` and record the 12 mismatches on `096078c`. Keep the six verified comparisons separate from the six missing PNGs. Attach the screen inventory and expected and actual digests.
- [ ] **FIX-19 · F8** Implement complete bounded branch-log export and extraction under the tag-only artifact policy. Test 0, 1, 6, 12 and all changed fixtures, missing or corrupt chunks, excess size and refusal of non-fixture data. Document how to collect a deterministic subset if output is truncated.
- [ ] **FIX-20 · F8** Compare clean API 29 boots with documented emulator and renderer settings. Identify and fix reproducible drift. Provide before, after and pixel differences for each reproduced case and document historical evidence limits.
- [ ] **FIX-21 · F6** Add four deterministic cases to ProductionComposeGoldenTest: resolved audio summary, short list, scrolling list and multilingual Player. Require named execution and paired PNG/hash exports in CI. Test the guard with each new case missing or skipped.
- [ ] **FIX-22 · F6, F8 · T18** Owner: inspect CI evidence for each changed screen and each new language case. Record approvals or rejections by name before pinning anything. Retain unresolved cases as open.
- [ ] **FIX-23 · F6, F8 · T18** Pin only approved results. Verify at least 24 distinct required pairs, an unchanged tracked test during CI and two independent passing runs at the same corrected SHA. Retain exact comparisons.

## 4. Close the remaining UI and transfer gaps

- [ ] **FIX-24 · F7 · T23** Owner: determine whether unknown failures use the generic summary or sanitized text. Align UI spec §7, DownloadRowPolicy, row tests and Details. Verify safe diagnostic access for an unclassified failure and all known messages.
- [ ] **FIX-25 · T41** Map an optional thumbnail to Downloads, including language jobs. Verify valid art, absent files, failed decoding, bounded memory use and offline display.
- [ ] **FIX-26 · T42** Identify the Add states still showing placeholders with available artwork. Test a valid thumbnail, unavailable preview and the large-text exception. If the reported state already works, capture evidence and correct its description.
- [ ] **FIX-27 · T43** Give an allowed-network queued item its own label and count. Test zero bytes queued, active with zero progress, blocked by Wi-Fi, retry wait and actual transfer.
- [ ] **FIX-28 · T44** Owner: decide the separate scope of subtitle edits after download. If wanted, specify and implement add, removal, offline behavior, file validation and playback refresh with dedicated tests. Otherwise document the static row and decision.
- [ ] **FIX-29 · T45** Replace the constant subtitle estimate with measured or neutral wording. Test unknown, small and over-1-MB files, plus no selection.
- [ ] **FIX-30 · T46** Capture Downloads with 1, 9 and 10+ failures at standard, 1.3x and 2.0x sizes in both themes. Check icon visibility, touch area and spoken count. Correct any overlap and add a regression check.
- [ ] **FIX-31 · T48** Check default and alternate container plans against actual fixture sizes. Carry the appropriate per-format values or mark uncertainty in row, footer and total. Cover missing estimates, overflow, quality changes and storage checks.
- [ ] **FIX-32 · T49** Exercise ordinary, manual language and delayed retries after local URLs expire. Preserve the fresh language path. Repair stale-plan behavior with identity checks and safe resume for changed bytes. Verify video and completed dubs stay intact.

## 5. Device and owner acceptance

Pin the agreed A54 serial for each authorized session. Record Android version, build type and revision. No live YouTube operation without the owner's approval each time. Automated layout, emulator and prior device results cannot sign off these items for the owner.

- [ ] **FIX-33 · T55** Run DiagnosticsPageInstrumentedTest on the A54 at a descendant of `eba6d0e`. Exercise a held response and successive taps. Record actual passes and skips.
- [ ] **FIX-34 · T55** At a descendant of `999a923`, verify the ordinary real-Library tests and the separate fixture-enabled successful-add method on the A54. Check the method status code even if the runner prints OK.
- [ ] **FIX-35 · T58** Measure the first rendered frame on matched A54 release builds. Report baseline and candidate SHAs, rendering setup, sample counts, raw timings, median and spread. Separate first install from ordinary fresh processes. Keep historical debug values labeled.
- [ ] **FIX-36 · T23, §7 Library** Owner: tap a list and grid item to open Video details, then use Continue on the featured item to resume directly.
- [ ] **FIX-37 · T23, §7 Add** Owner: inspect Quality, Audio languages and Subtitles pages, the summary and Back. Check the removal of the combined options card, format picker and source details.
- [ ] **FIX-38 · T23, §7 Downloads** Owner: verify speed in Details, completion text, storage, network and generic failure copy, and separate language rows.
- [ ] **FIX-39 · T23, §7 Settings** Owner: verify marked adjacent choices, Back icon and Diagnostics under About.
- [ ] **FIX-40 · T23, §7 Player** Owner: verify local state, quality and size, total duration, subtitle controls and absence of the former CC overlay.
- [ ] **FIX-41 · T23, §7 Recovery** Owner: use a controlled damaged-library fixture to verify the wording, available actions and Add tab without risking the personal Library.
- [ ] **FIX-42 · T23, §7 Add errors** Owner: check unavailable, offline live and sign-in wording separately using controlled responses.
- [ ] **FIX-43 · T23, §7 navigation** Owner: check the active highlight and the selected-only label at 2.0x with the other tabs still accessible.
- [ ] **FIX-44 · T24** Owner: switch while watching, then while paused. Record the visible hold, position, speed, subtitle selection and acceptance of the interruption.
- [ ] **FIX-45 · T25** Owner: with an approved live source, download several tracks, add one later and remove one. Verify offline playback and the surviving files. Record each step separately.
- [ ] **FIX-46 · T26** Owner: compare the marked original with the genuine original and default dub on an approved auto-dubbed video. Record mismatches and add a sanitized fixture for any parser correction.
- [ ] **FIX-47 · T27** Owner: complete TalkBack checks across the four tabs, subpages, recovery and Player. Verify focus return, distinct language labels, selection, locked reason, errors and confirmation.
- [ ] **FIX-48 · T28** Owner: use the phone's real large font settings. Check Settings, Downloads, Storage and About at 1.3x and larger, fixed actions, long lists and navigation. Restore the previous setting.
- [ ] **FIX-49 · T29** Owner: verify play, pause and seek from a paired Bluetooth device.
- [ ] **FIX-50 · T29** Owner: verify interruption and resumption around a real incoming call.
- [ ] **FIX-51 · T29** Owner: complete the earlier hardware walkthrough from Add to offline playback and record usability issues separately from the December acceptance exceptions.

## 6. Owner decisions and documentation

- [ ] **FIX-52 · T33** Owner: decide whether export is wanted, whether MP3 is required and where to save files. Record the distinction from Audio only quality and scope any approved work separately.
- [ ] **FIX-53 · T34** Owner: resolve precedence for original sections 2–7 and decide whether the redesign spec leaves draft status. Align both references with that decision.
- [ ] **FIX-54 · T35** Owner: decide whether longer audio may hold the final frame. Document the rule and test shorter, equal and longer dubs, including seeking near the end.
- [ ] **FIX-55 · T36** Owner: use FIX-44 and the ADR measurements to select reload or a smoother mechanism. If changing it, specify a measurable target and test position, play state, speed, subtitles, memory and fallback.
- [ ] **FIX-56 · T37** Owner: decide whether corruption permits Retry recovery. Keep safe export, support and explicit reset. Align the mockup, action policy and recovery tests for corrupted, transient and unsupported-schema conditions.
- [ ] **FIX-57 · T62** Add a dated handoff correction covering push, the tested core revision and actual CI results, including cancellation and follow-up smoke failure.
- [ ] **FIX-58 · T63** Correct UI spec §7 with the phone's debug first-frame comparison and late device classes, exceptions and skips. Include release numbers only with FIX-35 evidence. Reconcile the accepted large-text amendment and later Glass direction.
- [ ] **FIX-59 · T64** After FIX-55, reconcile ADR 0008's open mechanism question with the implemented reload, measured alternatives and owner decision. Preserve the remaining hardware and live-source qualifications.

## 7. Final verification

- [ ] **FIX-60** Run the repository's Rust, lint, JVM, debug assembly and Python governance checks on the integrated revision. Exercise affected device classes one at a time with local fixtures. Record ignored tests, feature flags and failures explicitly.
- [ ] **FIX-61** After an authorized push, record every workflow for the exact fix SHA, including job conclusions, method-level proof and screenshot evidence. Reconcile this list with the original 33 boxes. Document outstanding owner gates and any decision to defer a change.
