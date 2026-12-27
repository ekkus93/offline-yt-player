# ADR 0008: Several audio languages per video

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins. Its decisions stay in force; open points stay open.

Status: accepted (decided by the owner on 2026-12-23). Corrected the same day: the language choice is a subpage, not a sheet, so ADR 0005 is not amended. The player mechanism is confirmed by a spike before anything is built; see "Open points".

## Context

Some YouTube videos carry dubbed audio in many languages; one video tested on 2026-12-23 offered 23. The app downloads only the original audio: the YouTube parser drops every track that is not the default (`is_alternate_audio_track` in `core/src/youtube_source/parse.rs`).

The download pipeline was built around one video file plus at most one audio file. That assumption sits in three places:

- the download plan (`DownloadPlan` in `core/src/domain.rs`) and the code that builds it,
- the Add screen, whose Download options subpage offers one audio choice,
- the player, which merges one video source with one audio source (`LocalPlaybackPolicy.mediaSourceFor`, and `SplitAudioMediaSourceFactory` in `PlaybackSessionService.kt`).

The player's own model is already wider than that: `LocalPlaybackAsset` has a list of `LocalAudioTrack` (path, language, label). Nothing fills it with separately downloaded files today.

Each extra language costs about 48 MB for 50 minutes of video.

## Decision

A Library item holds one video, the original audio, any number of extra audio languages, and subtitles.

- **The original is always kept.** Every download includes the original audio. It cannot be deselected when adding and cannot be removed later. It is the player's fallback whenever another track is missing or unreadable.
- **Chosen per video.** There is no app-wide language setting. After a link is analyzed, the Add screen shows an audio summary (for example "Audio: Original (Korean), English") and a button that opens the Audio languages subpage.
- **Audio languages subpage.** A focused subpage, as the product spec asks for advanced download choices (`docs/OFFLINE_YT_PLAYER_SPEC.md` section 6.4: "a focused subpage, not a bottom sheet"). It lists the original first, checked and locked, then each other language the source offers with its name and download size. It follows the layout the Download options subpage already uses (`AdvancedDownloadOptions` in `DownloadSetupCard.kt`): a fixed header with Back, the list scrolling in a bounded region, and a fixed confirm action with the total size of the selection. Back leaves the subpage and keeps the previous selection.
- **Changeable later.** A Library item offers the same subpage. Checking a language downloads only that audio file; the video is not downloaded again. Unchecking a language deletes its file. Adding needs a network connection and a fresh analysis of the link, because the source's media links expire, so a language can be added only while the source still offers it.
- **Switchable while watching.** The Player's Audio control lists the original and every downloaded language. Switching keeps the position, the play/pause state, the speed and the subtitle choice. The choice is remembered per item. As with speed and subtitles (ADR 0006), the Audio control stays on the portrait Player and is not added to fullscreen.
- **Failures are per language.** If an extra language fails to download, the item is still added and plays with the original. The failed language shows on the Downloads screen and can be retried.
- **Rules that already apply to downloads apply to each language.** Extra languages count in the size shown before download and in the free-space check, and follow the Wi-Fi-only setting.
- **Format.** An extra language uses the same audio format choice as the original where the source offers it, and otherwise the closest compatible one.

### Boundaries

- The generic model describes an audio track by a stable track id, a language, a display name and whether it is the original. How a provider marks dubs stays inside its `MediaSource` adapter (ADR 0003). The direct-link source reports only an original, so its items show no language button.
- The Rust core owns the list of tracks, the plan, the files and their validation. Android owns the subpage, the Audio control and playback. The FFI stays coarse: analysis returns the track list, the download request names the chosen track ids, and one call each adds and removes a language on an existing item.
- Extra audio files live beside the item's other assets under `items/{item_id}/audio/`, named by track id, not by language, because two tracks can share a language.

## Relation to ADR 0005

No exception is needed. ADR 0005 lets content that can be arbitrarily long scroll and tells screens whose controls do not fit to move them to a focused subpage. A list of up to a few dozen languages, between a fixed header and a fixed confirm action, is that case, and the Download options subpage already works this way. An earlier version of this ADR (commit `7e76b19`) described a sheet and amended ADR 0005; both were withdrawn.

## Accessibility

Each row in the list is at least 48 dp and labeled for TalkBack with the language name, its size and whether it is selected. The locked original says why it cannot be unchecked. Selection is not shown by color alone.

## Testing

- Core: fixture tests for a source response with several audio tracks (tracks kept with language, name and original flag; two tracks sharing a language; a plan with the original plus chosen languages; adding and removing a language on an existing item; the original cannot be removed; a failed language leaves a playable item). Downloads run against the local HTTP fixture server, not live YouTube.
- Android unit: subpage state (original locked, sizes summed, Back keeps the previous selection) and the Audio control's labels and order.
- Instrumented: switching language during playback keeps position and play/pause state; removing the language that is playing falls back to the original.
- Goldens: the Add screen's audio summary, the Audio languages subpage with a short list and with a list long enough to scroll, and the Player's Audio control with several languages. The owner reviews the screenshots before any hash is pinned.

## Consequences

- `DownloadPlan`, the item's stored assets and the generated Kotlin bindings change. Existing Library items are read as "original only" and need no migration step.
- The Add screen's existing single audio choice ("Audio choices" in `DownloadSetupCard.kt`) is replaced by the summary and the Audio languages subpage.
- The subpage and the Add screen are redrawn by the planned UI revamp, so they are designed as part of it, not before it.

## Progress

Built in the Rust core on 2026-12-24, with fixture tests and no device or live YouTube run:

- **Analysis.** The YouTube parser keeps every audio track with its track id, language, display name and original flag. The original is the track the source names "original", else the source's default; it keeps its earlier identity, so a download that asks for no extra language is unchanged. Analysis returns the track list (`FfiMediaSummary.audio_tracks`, original first), empty for a source with one audio track.
- **Plan and download.** `enqueue_with_audio_tracks` names extra languages by track id. Each becomes an audio asset at `items/{item_id}/audio/{track_id}.{ext}` with the asset id `audio:{language}:{track_id}`. An unknown track id is refused, the original cannot be replaced by a dub, and a quality whose video file already contains its audio refuses extra languages.
- **Playback data.** `FfiLibraryPlaybackAsset.extra_audio_tracks` lists the stored extra languages with path, language and track id.
- **Failures per language.** In a download, the video, the original audio and the subtitles transfer first and are required; an extra language is optional. If one fails, the item is still added with everything else, and the language becomes a download of its own with the job id `{asset id}@{item id}`, recorded in the same transaction that adds the item. A failure that may pass (a dropped connection, a busy server) waits and retries by itself; one that will not is listed as failed and can be retried from Downloads. When it succeeds, the file joins the item. Pausing, canceling or a platform stop during an extra language still stops the whole download. Removing the item removes its language downloads at once, whatever state they are in, with their partial files; a running one is stopped. `ffi_audio_language_download` tells the app which Downloads rows are language downloads.
- **Stored names.** A stored audio file keeps its track's language, track id and display name (three nullable columns on `assets`, schema version 2). `FfiLibraryPlaybackAsset` gives the app the original's language and name and each extra language's name. Items downloaded earlier have no names, and neither does an original whose audio is inside the video file.
- **Removing a language.** `remove_audio_language` deletes one extra language from an item: its file, partial download and record, and a download of that language that is not running. The original cannot be removed, and a language that is downloading is refused until its download is canceled.
- **Adding a language later.** `add_audio_language(item_id, track_id)` resolves the source again for fresh links, plans the one audio file beside the item's existing files, and queues it as a language download, which the worker attaches to the item. It refuses an unknown language, the original, a language the item already has, an item whose audio is inside its video file, and a language that is already queued or downloading. If an earlier download of that language failed, was canceled or is stale, it is replaced with the fresh one; the app's Retry on a language row goes this way.

- **Inventory and repair (core, 2026-12-25).** `library_audio_inventory(library_root)` lists every stored or downloading extra language with its file state (present, missing, damaged, inaccessible, unsafe path, not saved), apart from the files offered for playback. `repair_audio_language(library_root, item_id, track_id)` fetches a missing or damaged one again with fresh links into the same record, and also retries a language that was never saved. It refuses a healthy, uncheckable or unsafe file. A repair attaches only while the item still stores the language, and removal drops a queued repair with the record. A path through a linked directory or outside the item can be neither repaired nor removed.
- **Repair and safe changes in the app (2026-12-25).** A language is played only when the inventory reports its file present. The Audio languages page lists every stored language whatever its state, repairs or removes a missing or damaged one, and never offers a stored one as new. A change with both additions and removals makes the additions only; the unchecked languages stay, and their removal is offered once the additions are saved and needs its own confirmation. Every removal needs that confirmation. Outcomes are kept per video and track in the app's `audio-language-changes` preferences, checked against the inventory and Downloads, and shown until dismissed. Run on the API 36 emulator only.
- **A replaced language needs every replacement (2026-12-26).** The old language and every language that replaces it are kept in the app's `audio-language-changes` preferences as their own record, which dismissing the results does not remove. Its removal is offered, and can be confirmed, only while the video's inventory lists every replacement with a sound file and no unfinished download; a finished download or a dismissed message counts for nothing. `remove_replaced_audio_language(library_root, item_id, track_id, replacement_track_ids, confirmed)` checks the same again and deletes inside one database write transaction, or names what is not ready and deletes nothing. It does not hash the files, and a file deleted outside the app during that call cannot be locked against. A request stored by an earlier build keeps the replacements it named; one that names none has to be chosen again. The owner decided on 2026-12-27 to keep trusting the ones that name them, knowing that such a request can lack a language that a later request overwrote. Removing a language by itself depends on nothing and keeps its own confirmation.

Expired links (core, 2026-12-25). A transfer refused with HTTP 403 or 410 makes the worker resolve the same item again and continue, whether the download was retried by hand, retried after a wait, resumed after a pause, or still running. The adapter is asked for the same quality, audio tracks and subtitle track (`MediaSource::refresh_download_plan`). Only the links, sizes and types in the stored plan change; an asset must keep its stream identity and its container, and the link must still lead to the same media (see the note of 2026-12-27 below). Files saved by an earlier attempt are not fetched again. A partial file continues only when the size is unchanged and the new server shows the validator recorded with it; otherwise that file starts again. A format or subtitle track that is no longer offered fails the download until the viewer chooses another (see "Choosing again" below); a dropped extra language fails only its own download. A refusal before any data from a link just replaced stands, and a download replaces its links at most 8 times until the viewer taps Retry. Covered by `core/tests/link_expiry.rs` against a loopback server.

Limits of the failure handling:

- Only 403 and 410 on a media link count as expiry. Another status is handled as before.
- A source that cannot be resolved again still fails: a direct link whose own address is signed and has expired.
- A file over 1 MiB of known size is fetched in ranges, which record no validator, so it starts again from zero, as it did before. So does a file whose server sends neither a strong entity tag nor a modification date.
- A separate original audio format is found again by its stream identity. (Until 2026-12-27 it was found by container and size, with the source's default as a fallback, which could substitute another stream.)
- A quality that is no longer offered fails the download even if its video file was already saved. Choosing again keeps the saved files that can still be used; another video does not reuse the old one.
- Not tried against a live source. That YouTube answers an expired link with 403 or 410 is assumed.

**2026-12-27: only the selected stream replaces an expired link** (review finding R5, FIX-32). This replaces the fallback described here before.

- **What is kept.** Each asset of a plan records its source's stream identity (`DownloadPlanAsset::stream_identity`), opaque outside the adapter. A default ("the original audio", "audio only", "best compatible") is recorded as the stream it stood for when the download was planned. For YouTube it is the itag, the audio language track id (also for the original, because the plain itag belongs to whichever track is original at the time) and the loudness-compression marker; for a subtitle, the track id; for a direct link, the link itself. It is stored in the plan's JSON, so there is no schema change.
- **Refresh.** A link is replaced only by one for the same item, asset, language and stream. The YouTube adapter looks each asset up by identity instead of planning the download anew. A default that is reordered or renamed changes nothing while the selected stream is still listed.
- **When it is gone.** The download fails with `SelectionUnavailable`, which is not retried by itself. Completed files stay. A whole video offers "Choose again" and Remove, and adding the link again says to choose it again in Downloads. A language or subtitle download offers Retry, which resolves that one file afresh and so chooses it anew. A dub that is gone from a full download fails only its own download.
- **Partial bytes** carry over only for the same stream identity, an unchanged size and a matching strong entity tag (or modification date where there is no entity tag). Otherwise that file starts again from zero.
- **Plans saved before identities were kept** download as before while their links work. When one needs new links, the stream is established only where the plan itself names it: the video of a `format:<itag>` choice, a subtitle track, a direct link. The original audio, "audio only" and a language track do not say which format was chosen, so these fail with `SelectionUnavailable` rather than guess. The itag in an expired link was not used to guess it.
- **Strictness.** If a YouTube response names no audio track where the plan's did (or the reverse), the identities differ and the viewer is asked to choose again, even though the stream might be the same.

**Decided by the owner, 2026-12-27:**

- **Retry after a repair conflict replaces the file that is there now.** A repair that stopped because the damaged file changed after it was requested may, on Retry, replace the damaged file found at that time. A healthy file is still never overwritten.
- **"Choose again" will be built.** Where the selected stream is gone, a whole video will offer a new choice for the missing file and keep the files already saved. (Built the same day; see below.)

**Choosing again (2026-12-27).** A whole video stopped with `SelectionUnavailable` offers "Choose again" (`core/src/choose_again.rs`).

- **Reading.** `download_choices` resolves the source and changes nothing. It lists the files that need a choice with what is offered for each and its size, the saved files that are kept, the files still to download and the dubs that will get their own download. A saved file counts only after its size and SHA-256 are checked; one that fails is downloaded again.
- **Choosing.** `choose_download_again` resolves again and rewrites only the chosen assets, with the new stream identity. Kept files are not touched. A file whose stream is still offered only gets a fresh link, and its partial bytes follow the same rule as any refresh. A replaced file, and its partial bytes, are deleted, so the new stream starts from zero. Only an option the viewer picked from the current answer is applied; nothing is substituted.
- **What can be chosen.** The rules are the ones Add uses. Where the plan has separate audio, only video without sound is offered, so the saved audio still belongs to it. Where the video that is gone had its own sound, a video without sound may be offered together with the default original audio, and the option says so. Audio is offered only from the original track, in a format that plays with the video. Gone subtitles can be replaced by another track or left out. A dub that is gone is not chosen here: as in any full download, it becomes its own download with Retry. If nothing compatible is offered, the screen says so and only Remove is left.
- **Safety.** The write happens only if, inside the transaction, the download is still the same failed attempt with the same plan. A second tap, a removal or a retry in between changes nothing. The publication lock is taken before the database. No schema change.
- **Tests.** `core/tests/choose_again.rs` (core, loopback server), `ChooseAgainScreenInstrumentedTest` (screen, fake gateway) and, since 2026-12-27, `ChooseAgainFixtureSourceInstrumentedTest`: from the Downloads row to the Library with the app's own gateways, scheduler, worker and core, on the test-only fixture source. There the audio stream is withdrawn and another of the original is chosen. A withdrawn video or subtitle track is not tried end to end, and neither is a live source.

Not built yet:

- **How the original is recognized** has been checked against fixtures only, not against a live response for an auto-dubbed video.
- **Android screens: built on 2026-12-24.** Add has the Audio languages page (the original marked "Original, always kept", extras toggled, each with its size). Downloads shows a language download as its own row, such as "English audio, 21 MB of 39 MB". Video details has an Audio languages page that adds and removes languages through `add_audio_language` and `remove_audio_language`. Covered by instrumented tests with fixture data on the A54 and the API 29 and 36 emulators. Against a live source, adding and removing a language has not been tried.
- **Seamless switching** (built 2026-12-26; see "Switching languages"). On 2026-12-24 a switch reloaded the player, so the picture holds on its last frame for about 0.2 to 0.8 s (measured on the A54 on 2026-12-24; the frame stays on screen). Loading every audio file at once and switching tracks measured about 0.13 to 0.35 s on a bare player on the emulator and still rebuffers. Whether the hold is acceptable is the owner's call after trying it by hand. (2026-12-26: the owner decided on a smoother switch.)
- **A dub longer than the video.** Decided by the owner on 2026-12-26; see "Dubs of another length".
- **End-to-end proof from a real Library row to the Player: covered on 2026-12-24, except Android process death.** `LibraryAudioLanguagesRealLibraryInstrumentedTest` uses the real app, database, core and download worker with media served from loopback: removing a language deletes it from the page, the database and the disk, and a downloaded language arrives on the page and plays. It passed on the A54 and the API 29 and 36 emulators.
- **A successful add from the page** needs the source resolved again, which only YouTube could do. The core has a test-only cargo feature, `fixture-sources`, off by default, that adds a loopback source offering several audio languages; with it, `LibraryAddAudioLanguageFixtureSourceInstrumentedTest` adds a language from the page and plays it (API 29 and 36 emulators); on a default build that class skips. Release packaging refuses a core library built with that feature (`verifyReleaseRustLibrariesHaveNoFixtureSources`). CI does not build the feature for Android, so CI does not run that test yet.

Built in the Android app below the screens on 2026-12-24, with JVM unit tests only and nothing run on a device:

- **Add.** The languages a source offers reach the download setup. `AudioLanguageSelectionPolicy` holds the selection rules: the original is always kept, nothing extra is chosen by default, the choice is hidden for a source with one audio track, and extras are unavailable for a quality whose audio is inside its video file. The chosen languages are passed to `enqueue_with_audio_tracks`.
- **Downloads.** A language download is marked on its row model with its language ("Audio: French"). Retrying one calls `repair_audio_language` for fresh links (`add_audio_language` until 2026-12-25). On Android 14 and later, the job that downloaded a video now also runs that video's waiting language downloads; before this, one created by the worker waited until the app was next opened.
- **Library and Player data.** A video's stored languages and names reach the playback model and survive recreation. `AudioLanguagePolicy` gives the ordered list (original first), its labels, the default and the cycling order. The app can call `remove_audio_language`.

## Switching languages (decided by the owner, 2026-12-26)

**Decision (FIX-55):** switching should be smoother than reloading. All of a video's saved audio files are loaded together in one merged source and a switch is a track selection. The reload at the current position, keeping play or pause, speed and subtitles, stays only as the fallback.

**Accepted target**, for the Samsung A54 in a release build, in 95% of 40 switches:

- the new language is heard within 300 ms;
- the picture is held at most 250 ms and is never black;
- the position never jumps back: no drift when paused, at most 100 ms ahead while playing;
- speed, subtitle choice and play or pause are unchanged;
- memory grows by at most 15 MB after 20 switches;
- the first frame on opening is at most 30% and 300 ms slower than before.

**The phone figures are estimates and await measurement on the A54.** On the emulator the automated test requires 500 ms for the audio and for the picture hold, and also that nothing was reloaded.

**As built** (`PlaybackScreen.kt`, `LocalPlaybackPolicy`, `AudioLanguagePolicy`):

- The media item's ID carries every audio file, original first, and the service merges them beside the video (or beside the original, for an audio-only item). The media session still has one item per video.
- Media3 names each audio track group after its source in the merge, which maps a group to its file. The Player selects the wanted group while the item is paused and starts only once it is selected, because Media3 does not pick the original by itself. Audio overrides are cleared before each load.
- A language file that is missing, empty or not audio is left out when the video opens (one bad file would otherwise stop the whole video from opening) and is not offered until the video is opened again. A file removed while the video is open is skipped at the next switch. The open video's file list does not otherwise change.
- **Fallback to reloading** one file at a time: any player error from the merged source (a file cut short or damaged is found only here); audio tracks that do not match the files one for one; more than 8 audio files (2, 4 and 8 were measured). If the selected language then fails too, the original plays. The last picture stays up, and "Switching audio…" appears if it takes more than 0.3 s.

**Play/Pause during a switch** (2026-12-26). Both ways of switching put the player through a short loading state, during which it is not playing although playback is still wanted. The Play/Pause button and its icon decided from "is playing", so there they offered Play, and a tap asked to play instead of pausing: the tap was lost. They now decide as Media3's notification and headset button already did (`Util.shouldShowPlayButton`, `Util.handlePlayPauseButtonAction`). Shown on the emulator only, by `PlayerPlayPauseDuringLoadingInstrumentedTest`.

**Measured** on the Android 16 emulator, debug build, 2026-12-26, on a busy host (load average 9 to 18). Not phone evidence. The time starts when the Audio control's handler has told the player, so it leaves out the touch itself. Median and worst of 40:

| | AAC and AAC | AAC and Opus |
|---|---|---|
| Playing: new audio | 316 / 458 ms | 434 / 723 ms (6 of 40 over 500 ms) |
| Playing: picture hold | 217 / 366 ms | 350 / 567 ms |
| Paused: ready | 158 / 227 ms | 267 / 367 ms |
| Memory (PSS) growth after 20 | 2.5 MB | 0.1 MB |

Opening with two files loaded against one (median of 8): 1465 against 1593 ms, so no difference outside noise.

**Audio files in different formats** (AAC beside Opus) need a new audio decoder at every switch; two files of one format keep the decoder. While playing, the new audio then takes about 0.4 to 0.5 s at the median and up to 0.8 s, and the picture is held about 0.4 s (up to 0.7 s). **The 500 ms test threshold for 95% of switches is usually missed** (one passing run among seven; 3 to 7 of 40 audio starts over it, host load 7 to 15), so the automated test holds only the medians to it for this case. Loading the video again instead was measured on the same host and was slower: audio 591 / 797 ms, picture hold 391 / 500 ms, paused 448 / 611 ms. So these switches select a track like any other. Whether this meets the 300 ms phone target is not known.

**Earlier measurements.** The reload: the picture holds on its last frame for about 0.2 to 0.8 s, on the A54, 2026-12-24 (the record states neither the build type nor the number of samples). Switching tracks with every file loaded: about 0.13 to 0.35 s on a bare player on the emulator, still rebuffering.

Still not shown: the figures and the look on the phone, a release build, and adding, removing and switching languages from a live source.

## Dubs of another length (decided by the owner, 2026-12-26)

**FIX-54:** a dub longer than the video plays on over the last picture until the audio ends. The length and the seek bar are the video's, so the audio past it cannot be sought to, and the position shown stops at the length ("0:20" of "0:20", not "0:24"). The video counts as ended when the audio ends; the stored resume position is that of a finished video. A shorter dub goes silent and the video plays to its end.

## Out of scope

- An app-wide default or preferred language.
- Saving a video's audio as a separate file (MP3 or M4A). It needs its own decision. (2026-12-25: partly decided in ADR 0009; not built.)
- Any change to subtitles. Adding and removing them later was decided separately; see "Later: subtitles".

## Later: subtitles (decided by the owner, 2026-12-25)

Subtitles can be added to and removed from a saved video, following the design above for audio languages. The page and its wording are in `docs/UI_UX_SPEC_2026-12-23.md`, "Subtitles of a saved video".

- **Storage.** A video keeps any number of subtitle tracks, one asset per language and track id. A track added later is stored under `subtitles/` beside the video, in a file named for its asset id, so two tracks of one language do not collide. The only schema change is the nullable `assets.track_auto_generated` column, added without a version bump; a track saved before it is not known to be generated and is shown without "(auto)".
- **Adding and repairing** resolve the source afresh, so an expired link is not reused, and run as one small download per track (`subtitle:<language>:<track id>@<item>`), with the network rule, retry, cancel and restart behavior of an added audio language. A failure never changes the video. A track the source no longer offers fails only its own download.
- **Removing** works offline, needs confirmation, and deletes only that track's file and record, under the path rules used for audio.
- **Boundary.** New FFI calls `add_subtitle`, `repair_subtitle`, `remove_subtitle`, `library_subtitle_inventory` and `ffi_subtitle_download`; two new fields on the playback subtitle record.
- **Limits.** Adding a video still downloads at most one subtitle track. A downloaded file is checked for being non-empty and, for WebVTT, for its signature, not for the validity of its cues. In the Player two tracks of one language are told apart by their names.

## Open points

- **Player mechanism.** A spike must show that Media3 can merge one video file with several separate audio files and switch between them without interrupting playback. If it cannot, the fallback is to combine the audio tracks into one file after download, which the player already handles (tracks inside a file, commit `61595a0`); that would need its own decision before building.

Built on 2026-12-24 and run on the A54 (Android 17) and the API 36 emulator (switching by reload, replaced on 2026-12-26):

- **Switching in the Player.** For a video with extra language files, the Audio control cycles the original and each language through `AudioLanguagePolicy`; each switch reloads at the current position and keeps the play or pause state, speed and subtitle choice. A missing or unreadable language file falls back to the original at the same position. A video without extra files behaves as before. Fullscreen has no Audio control (ADR 0006).
- **Remembered per video.** `library_items.selected_audio_track_id` (part of schema version 2) stores the choice; `ffi_save_selected_audio_track` refuses a language the item does not have, and removing a language clears a choice that pointed at it. The Player saves each choice off the main thread and a video opens in the language last chosen; a failed save does not interrupt playback.
- **Sizes.** `FfiAudioChoice` states each audio format's size and which one is the default, so the Add estimate is video plus the audio that will be downloaded plus the chosen languages. The Player's size counts every stored language file. The selected subtitle is added when the source states its size; no source states one today, so the size then reads "X plus subtitles" and the Subtitles page says "Subtitle size unavailable." For what the app can ask for, the figures match the plan: the Add screen names no audio format, so the original is the default stream and each extra language is the stream in that stream's container, and the plan fetches those same streams. The numbers are the sizes the source states at analysis. A size the source does not state, or one over 64 GiB (the core's `max_asset_bytes`), reads as unavailable in the row, the footer and the total. Still approximate: the plan reads the source again, so a size can change between analysis and download. The language's stream depends on the container of the original beside it, so since 2026-12-27 each language also carries its size per container (`FfiAudioTrack.container_sizes`). A video saved earlier keeps its original, which need not be in the container the source now defaults to: the Library's Audio languages page states the size beside the stored file's container. A caller that names an original format in another container through the FFI (the app has no such control) is covered the same way, on the Add screen too. A size the source does not state for that stream reads as unknown rather than showing the default's, and the footer then says so. The storage-space check is made file by file with each file's planned size; nothing compares the whole download's total with the free space before it starts.
- **Names.** One rule names a language everywhere: the stored name, else the language's name in the device's language, else the code. A track that states none of these is "Original" or "Track <track id>". Tracks of one video that share a name are told apart (2026-12-25): the original gets " (original)" and each other track " (track <track id>)". The app remembers which names were shared, so a track keeps its label when its twin is not downloaded, was removed or cannot be listed. Names are local to a video (2026-12-27, review finding R3): a stored or queued track's name is the one the Library keeps with that item, and what the app remembers itself is kept under the item's id (`audio-track-names-by-video` preferences), so nothing is taken from another video that lists the same track id. A Downloads row reads its name from that item's inventory. A track with no stored name is called by its language. That memory is not part of the Library, so clearing it can drop an addition; the entries of earlier builds, which named no video, are left unread, so a label remembered there is dropped until the twin is listed again. In the app, the original and each extra track are told apart by type (`AudioTrackKey`), never by a reserved track id.

Open, recorded 2026-12-25:

- **Open: total free space.** Nothing checks a whole download's total size against free space before it starts; the check is file by file as each transfer starts.
- **Open: large files after a link expiry.** A file over 1 MiB of known size starts again from zero after its link is replaced (see "Limits of the failure handling").
