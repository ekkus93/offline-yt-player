# UI and audio follow-up specification

Draft · 2026-12-26 · [Implementation checklist](UI_AND_AUDIO_REVIEW_FOLLOWUP_TODO_2026-12-26.md)

The review of `8deeaec` against the [December 25 checklist](UI_AND_AUDIO_REVIEW_FIXES_TODO_2026-12-25.md) verified 19 tasks, found 19 partial and one incorrect, and left 22 unverified. FIX numbers below refer to that checklist. R1 and R2 have isolated reproductions. R3–R6 come from code inspection. Prioritize R1 and R2 before signing off on offline audio changes. Keep existing user data, attachment identity and explicit deletion consent throughout upgrades.

## R1 · Require every replacement at removal time · High · FIX-06–08

French completes, Spanish waits and German depends on both. Dismiss the result, lose French and finish Spanish. The JVM reproduction offered to remove German because the missing log entry counted as success.

Persist the item, old attachment and required replacement IDs independently of dismissible messages in AudioLanguageChanges. When restoring older pending requests with incomplete dependencies, require a fresh selection. Resolve each dependency against the same item's current playable inventory. A completed job alone cannot establish availability. Missing, unreadable, invalid, canceled, failed and pending replacements block the whole dependent removal. Explain which track needs attention and allow retry without discarding successful work.

Check when offering removal and again on confirmation in LibraryAudioPage. Pass the dependency set through the gateway and serialize validation with the destructive operation against library changes. If evidence changes or validation fails, stop and refresh the warning. Never delete automatically. Keep standalone removal available with its own confirmation. Test acknowledgment, Back, rotation, process restart and disappearance while the dialog is open. Verify the old file, manifest and remembered selection survive rejection. Successful confirmation removes exactly the reviewed IDs.

## R2 · Preserve a restored attachment · Medium · FIX-02,03,08

The repair fixture restored a healthy French file after enqueue. The worker still fetched `/fresh/fr.4`. A rename at publication can replace restored bytes. Cover audio_language_add.rs, worker.rs and download.rs together.

Revalidate item, attachment, safe path and current file state before fetching and when committing staged bytes. A healthy return before execution means zero media requests. A return during transfer wins over staged data. Coordinate publication with deletion and repair, use no-clobber publication for missing targets and replace only the damaged instance authorized for repair. On uncertain identity preserve the destination and report a retryable conflict. Do not follow unsafe paths or resurrect deleted rows. Reconcile job state and temporary files after cancellation or restart.

Use deterministic barriers at enqueue, transfer and commit. Restore distinguishable valid bytes and verify exact contents, one registration, selected track, sibling files, original video and terminal queue state. Retain the ordinary repair success case.

## R3 · Keep track names local to a video · Medium · FIX-05,08

AudioTrackNames and AudioLanguageSelectionPolicy can share the last label for two videos with the same provider ID and language. Persist labels by item and attachment. Use item-local stable disambiguation for duplicate names and a neutral fallback for legacy rows without metadata. Do not infer a label from a different video. Keep display strings independent of selection and deletion keys.

Use two items with `de.1` and different names. Reverse response and display order, store a subset, restart cold and inspect Add, Library, Downloads, Player, spoken labels and confirmation. Delete one and verify both the other item's name and file.

## R4 · Expose the complete removal warning · Medium · FIX-05–07,48

LibraryAudioPage truncates the warning after eight lines. Provide a bounded, scrollable list with full distinguishing names, consequences and replacement state. Keep Cancel and confirmation reachable with large text. Expose each row and action in reading order, restore focus on dismissal and invalidate confirmation if the reviewed selection changes. Check any shared subtitle warning for the same restriction.

At normal, 1.3× and 2× text in portrait, use long multilingual names exceeding eight lines. Reach the last entry visually and by accessibility actions. Compare the full list with the command IDs. Cancel must preserve every file. Test confirmation and R1 invalidation separately.

## R5 · Preserve the selected original stream across expiry · Medium · FIX-32

link_refresh.rs and youtube_source.rs can substitute the provider default when the selected original disappears. Container and byte length can match across distinct streams. Persist source-scoped stream identity with the plan, including the resolved default. Refresh only the same item, asset role, language and selected format. If the source no longer offers it or a legacy plan cannot establish identity, stop with a clear re-selection path. Preserve completed assets. Resume partial bytes only with valid continuity evidence, otherwise restart that asset from zero. Update ADR 0008's fallback description with the chosen migration behavior.

Use loopback 403 and 410 responses with equal-size same-container alternatives, reordered defaults, missing formats, changed validators and restarts. Cover ordinary, manual language and delayed retries. Assert requested paths, byte ranges and final files, including untouched video and completed dubs.

## R6 · Bound screenshot log extraction · Medium · FIX-19

extract_golden_pngs_from_log.py can fail on missing status or allocate a missing-number list using an unchecked declaration. Share the exporter's fixture allowlist, byte, chunk and aggregate limits. Bound input processing before buffering. Validate status, required fields, positive sizes, chunk width and the exact count implied by encoded length before iterating. Reject duplicate, malformed, oversized or out-of-range data. Keep diagnostics bounded. Verify PNG and raster digests before writing inside the chosen output directory. Report failures per case, continue independent valid cases and return failure for incomplete requested evidence.

Round-trip 0, 1, 6, 12 and all 24 changed fixtures. Exercise missing status, excessive counts without payload, inconsistent sizes, corruption, truncation, duplicate chunks and non-fixture names. Verify deterministic subset recovery under the existing tag-only artifact policy.

## Open bugs from the 2026-12-27 CI rounds

Two observations stay open with no established cause. Neither is fixed. Both are recorded here so a future session starts from the evidence instead of rediscovering it.

**The German row that never appeared.** CI run 52186299545 at `ebf84e9` failed `LibraryAddAudioLanguageFixtureSourceInstrumentedTest#addingALanguageFromThePageDownloadsItAndItPlays`: the German row did not appear on the Audio languages page within the 10 s wait (log kept on this machine in `tmp/ci-ebf84e9/fail-52186299545.log`). Many local rounds on up to four emulators never reproduced it (`tmp/ci-two-green-logs/german/`). Commit `5a2e65c` makes the wait fail with the page's visible text and the fixture source's request list, so a CI recurrence will show what the page displayed. Until a recurrence is explained, a rare bug in the app is still possible; treat a recurrence as evidence to diagnose, not a flake to rerun away.

**The hidden copy that outlives a kill.** When a language download finishes, its transferred file is copied from the partial into its final path before the record commits, and the hidden transfer files are removed only after the commit (`core/src/worker/language.rs`, `core/src/publication.rs`). If the app is killed in that instant a hidden copy can stay on the phone and waste space until the video is removed, because removal is what deletes those paths (`core/src/deletion.rs`). Startup reconciliation reclaims orphaned `.partial` and `.resume.json` names, but only when no work is queued or staged, and it never collects a replacement's `.replaced` aside (`core/src/startup_reconciliation.rs`). The exact kill window and which file survives are not confirmed. The behavior is harmless and rare.

## Remaining acceptance requirements

The [prior specification](UI_AND_AUDIO_REVIEW_FIXES_SPEC_2026-12-25.md) supplies the original test matrices. Reuse qualifying evidence by revision and method. Keep evidence of visual approval separate from matching image hashes. Retain the six missing historical images as unknown unless authentic copies surface. Record alternate-container size uncertainty consistently across estimates and storage decisions. Resolve recovery actions with the owner before aligning the mockup and policy.

Use the phone and owner gates in the checklist for physical observations. For switching, report mixed-codec tail latency separately from medians. Retain missed targets and the owner's disposition. For each result record revision, environment, command or decision, outcome, skips and a durable evidence reference. A blocked or deferred check stays visible. Reconcile the integrated revision with both earlier checklists before closure.
