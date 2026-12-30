# UI and audio languages review fixes

Draft, 2026-12-25 · [Implementation checklist](UI_AND_AUDIO_REVIEW_FIXES_TODO_2026-12-25.md)

## Scope and evidence

This document records the eight findings from the review of `096078c`. It also carries forward the open work from the [December 25 checklist](TODO_UI_AND_AUDIO_LANGUAGES_2026-12-25.md). T numbers below are line numbers in that checklist at the reviewed revision. F numbers identify review findings. The [UI spec, sections 7 and 8](UI_UX_SPEC_2026-12-23.md), [ADR 0008](adr/0008-multiple-audio-languages.md), [portrait rules](adr/0005-portrait-only-ui.md) and [CI artifact policy](CI_ARTIFACT_TAG_POLICY.md) govern acceptance. Owner choices below are still open. These proposals do not settle them.

The original SHA `b4b1c08` had ten successful workflows and a canceled Android build job in [CI](https://github.com/ekkus93/offline-yt-player/actions/runs/51782069774). [API 29 smoke](https://github.com/ekkus93/offline-yt-player/actions/runs/51782069709) passed its 20 pinned images. The next commit added only the checklist. Its [smoke run](https://github.com/ekkus93/offline-yt-player/actions/runs/51782949885) failed 12 image comparisons. The host review ran 472 Rust tests with one manual live test ignored, 575 JVM tests and 77 Python tests. Lint reported zero errors. These results establish the starting point. Each fix needs evidence on its own revision.

## F1. Repair a missing language without downloading the video again

**High priority.** When a French file goes missing, LibraryAudioMapping filters it out of playback. LibraryAudioPage then presents it as new, while core/src/audio_language_add.rs refuses it because the asset row still exists.

- Keep the persistent asset inventory distinct from the list of files safe to play. Join them by item and stable track ID. Preserve the original, every healthy dub, subtitles, position and video. Never pass an unsafe path to Media3 or treat a permission failure as proof of deletion.
- Show a missing stored extra even offline and when the provider drops it. Offer removal of the stale record offline, with explicit confirmation. Offer repair when the source can supply the same track. Explain unavailable, busy, failed and queued states. Fall back to the original while unavailable.
- Rust must recheck the item, track ownership, safe path and current job state before changing anything. Resolve fresh links and validate a one-track plan. Keep repair retryable after an error, cancel or process restart. A concurrent repair, removal or item deletion must not duplicate a job, replace a healthy file or resurrect a removed item. Clear obsolete saved choices on removal. Retain original-file and path protections.
- Acceptance: delete just one extra fixture file outside the app, reopen the Library, repair it, and verify one extra request, one attached asset and audible selection offline. Repeat with no source offer and remove the stale record. Cover missing, forbidden and linked paths separately. Extend LibraryAudioMappingTest, the core add and removal tests and the real Library device suite.

## F2. Make language changes safe across failures and navigation

**Medium priority.** LibraryAudioPage currently deletes unchecked extras before trying additions. LibraryScreen clears feedback on a repository refresh. A viewer can lose German and see no explanation when French resolution fails.

Proposed interaction: separate replacement from destructive confirmation. When a batch contains both, start additions first. Keep the old selections on disk while replacements are queued. Offer a separate, explicit removal action only after the requested replacements are attached and playable. Never convert a queued job into evidence of a successful replacement. A viewer can still choose a removal-only operation offline.

- Show the exact affected tracks and any known space cost before confirmation. Keep the original locked. If space is insufficient, explain the constraint and let the viewer decide separately whether to free space.
- Keep operation identity and per-track outcomes outside the transient subpage. Reconcile with durable state after refresh or restart. Back must not silently continue an unconfirmed deletion. Show which requests succeeded, failed or still need scheduling. Reapplying changes must avoid repeating completed work.
- Preserve a readable, accessible result through an immediate refresh, navigation and a download finishing before the UI returns. Show completion when already finished. Keep failures available until acknowledged or superseded by a relevant result.
- Acceptance: start with German, select French instead, disconnect after analysis, then confirm. German still plays. Repeat with a failed transfer, a scheduler rejection after enqueue, a second addition failing, Back, rotation/recreation, process loss and a successful instant transfer. Verify disk, database, queue, selected audio and visible feedback together.

## F3. Distinguish tracks with identical names

**Medium priority.** LibraryAudioPage and AddPresentation can show identical choices and removal warnings, while AudioLanguagePolicy numbers repeated names in the Player.

Use one naming rule for Add, Library summaries and rows, removal prompts, Downloads, Player and accessibility descriptions. Preserve the stored display name, localized language and code fallback order. Give otherwise identical names a stable, readable distinction derived from identity or persisted ordering. A source reorder, changing estimates or downloading only a subset must leave the viewer able to identify the same track. Keep the original clearly marked. Avoid exposing provider URLs, tokens and paths.

Acceptance: two tracks with matching names and identical or unknown sizes remain independently selectable. Reverse the source order, reopen the item and remove one. The same distinguishing text must be readable and announced at confirmation. Verify the chosen file plays and the other survives deletion.

## F4. Separate provider IDs from UI keys

**Medium priority.** The parser accepts `original` and `library-audio-note` as track IDs. LibraryAudioPage also uses these strings for synthetic rows, and the Player reserves `original` for its fallback.

Represent the original, extra tracks and status rows with separate identities. Use type-safe or namespaced, saveable keys for Compose. Keep wire and stored IDs intact. Map the original to the existing null database choice explicitly. Audit the Player, saved state, remembered choices, Library draft and mutation calls together. Keep older records readable.

Acceptance: feed both IDs through a fixture with the original and a note visible. Scroll through every row, switch to each extra, restore the selection and remove each extra. No duplicate key, lost track, incorrect fallback or original deletion is allowed. Keep malformed IDs rejected at the source boundary.

## F5. Prove split A/V playback actually executed

**Medium priority.** The class gate can pass on file identity alone. The public API 29 smoke log proves class execution. Historical local method results predict two ordinary passes on API 29 and one on API 36. The CI count needs its own evidence.

| Rmd1502SplitAvOfflineInstrumentedTest method | API 29 ordinary smoke | API 36 ordinary run | API 29 cold start |
|---|---|---|---|
| scheduledSeparateVideoAndAudioPlayOfflineThroughCanonicalSession | Required | SDK skip | Outside this job |
| fileIdentityRejectsDeviceProtectedLookalike | Required | Required | Run by name |
| coldStartSeedPersistsSeparateVideoAndAudio | Phase skip | Phase skip | Run with seed argument |
| coldStartVerificationReopensPersistedSplitAvOffline | Phase skip | Phase skip | Run with verify argument |

Keep one instrumentation class per install in normal smoke. In scripts/run_base_android_smoke.sh, require both API 29 methods by name using the existing method guard. Print the exact names, counts and skips from fresh results before cleanup. Missing, malformed, entirely skipped or partially skipped required methods fail that lane. Preserve the separate host-controlled process and network transitions in android-cold-start.yml. Report distinct methods separately from invocations. If the old job lacks XML, record that limit and obtain new evidence on an identified commit.

## F6. Cover the four missing audio screenshots

**Low priority.** ProductionComposeGoldenTest lacks the four states required by ADR 0008. Capture the resolved Add summary with extras, a short language page, a long list with visible scrolling content and fixed confirm action, and a Player with several stored choices and one selected. Use deterministic assets, locale, names, sizes, scroll position and player state.

Require each method by name and verify each PNG and raster digest in CI. Preserve the existing 20 cases. The resulting set must include at least 24 distinct validated pairs. Review controls, labels, original lock, duplicate names, contrast and clipping. The owner must review new or changed images before any hash is pinned. Keep CI's source-diff check and tag-only upload rule.

## F7. Reconcile error messages and audio sizes

**Low priority.** The spec lists three failure summaries. DownloadRowPolicy currently includes any unknown redacted error in the row. The owner should decide whether the three messages are exhaustive. If they are, use the generic summary for unknown errors and show a bounded, redacted reason in Details. Otherwise document and test the actual fallback. Preserve the language prefix and existing network and storage classifications. Test empty, unknown, storage, network and sensitive provider messages. Update DownloadPresentationPolicyTest and the rendered UI assertions together.

On Add and Library language pages, announce the original's name, locked selection, reason and size together when the size is known. Show a clear unknown state otherwise. Keep each size in the total exactly once. Preserve a reachable target of at least 48 dp and a non-color selection cue. Check the semantics tree and the actual TalkBack reading order.

## F8. Collect every changed screenshot and stabilize CI

**Medium priority.** The second smoke run emitted 20 digest pairs and 12 mismatches. The six recovered pairs differed by a combined 24 pixels, with a maximum channel difference of 1/255. The exporter stopped at six. The other six images and the rendering cause remain unknown.

| Evidence in run 51782949885 | Screens |
|---|---|
| PNG and digest | add_invalid, add_resolved, add_resolved_dark, downloads_active_dark, download_setup, downloads_failure |
| Digest only | library_populated_dark, player, settings_hub_dark, downloads_active, downloads_failure_dark, large_font_settings |

1. Extend scripts/print_changed_golden_pngs.py and scripts/extract_golden_pngs_from_log.py together. Use bounded, numbered chunks for fixed test fixtures. Emit a manifest with case names, lengths and digests. If a log budget prevents a complete export, fail clearly and provide a way to collect the remaining cases in deterministic subsets. Keep artifact uploads tag-only. Exclude private app data.
2. Record emulator API, system image revision, ABI, renderer, device profile, density, locale, font scale, animation state and relevant tool versions. Compare the same inputs across two independent clean boots. Investigate differences in rasterization, fonts, rendering and asynchronous readiness. Preserve exact hash checks while investigating.
3. Test extraction with zero, one, six, twelve and all mismatches, truncated or repeated chunks, excessive sizes and corrupt digests. Verify recovered PNGs against the logged ARGB raster hashes and compare them with the approved local images. Keep all failures visible even if extraction fails.
4. Provide a comparison for every reproducible mismatch. Obtain owner approval before accepting a second variant or changing any baseline. Record unexplained historical cases explicitly if they cannot be reproduced. Require two successful independent runs on a single corrected revision with the approved pinned set.

## Remaining acceptance work

These requirements preserve the open review items outside F1–F8. Each T number links to its original wording through the companion checklist.

- **Download and Library UI (T41–49).** Carry optional bounded artwork into Downloads and retain safe fallbacks. Reproduce Add's exact missing-art state first, since resolved Add already decodes available thumbnails. Distinguish queued from transferring at zero bytes, preserve network wait reasons and omit stale speed. Verify badge readability visually and through accessibility at ordinary and large sizes. Show byte-backed subtitle estimates or neutral wording. After-download subtitle changes need their own scope decision under ADR 0008. F2 covers the short completion message.
- **Size and retry (T48–49).** Match the estimate to the container the planner selects or show uncertainty when a matching estimate is absent. Cover an unknown size and a quality change. Preserve the existing language Retry path through fresh analysis. Verify stale ordinary and delayed automatic retries with an expiring local fixture. Re-resolve only the same item and requested formats, validate changed links and partial transfers, and avoid duplicate work or loss of usable data.
- **Device coverage (T53–58).** Isolate a fixture-enabled debug build from production, require an executed test, and retain the release packaging guard. Measure the extra smoke runtime before choosing classes. Verify a different process ID after a forced stop, persisted choice and missing-track fallback. Exercise Diagnostics during pending loads with both manual drag and accessibility scrolling. Compare matching release builds on the same phone using the same first-frame event and sample conditions.
- **Owner evidence (T23–29, T33–37).** Automated checks support the hand walkthrough. Only the owner can approve it, decide viewing preferences or authorize a live YouTube check on each occasion. Use the shared A54 only with a current reservation and its serial pinned. Preserve data and existing device settings. Do not use a runner that uninstalls the personal app. Keep the three earlier hardware exceptions visible.
- **History and decisions (T62–64).** Date corrections to the handoff, spec and ADR. Preserve prior measurements with build type and sample counts. Distinguish the release measurement from debug history. Reconcile the original spec, later Marquee decision and approved scrolling exception. Record the current reload behavior independently of the pending owner decision.

## Completion rule

Use the [matching TODO](UI_AND_AUDIO_REVIEW_FIXES_TODO_2026-12-25.md) for execution. Each closure needs the exact SHA, test or decision, environment, result, and evidence location. A partial pass, canceled job, skipped method or owner check without a recorded outcome stays open. Keep the historical workflow result even when later code passes. A decision against a feature closes its decision record only after the owner records the outcome and reconciles the applicable requirements.
