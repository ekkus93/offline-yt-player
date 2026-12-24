# ADR 0008: Several audio languages per video

Status: accepted (decided by the owner on 2026-12-23; amends ADR 0005). The player mechanism is confirmed by a spike before anything is built; see "Open points".

## Context

Some YouTube videos carry dubbed audio in many languages; one video tested on 2026-12-23 offered 23. The app downloads only the original audio: the YouTube parser drops every track that is not the default (`is_alternate_audio_track` in `core/src/youtube_source/parse.rs`).

The download pipeline was built around one video file plus at most one audio file. That assumption sits in three places:

- the download plan (`DownloadPlan` in `core/src/domain.rs`) and the code that builds it,
- the Add screen, which offers one audio choice,
- the player, which merges one video source with one audio source (`LocalPlaybackPolicy.mediaSourceFor`, and `SplitAudioMediaSourceFactory` in `PlaybackSessionService.kt`).

The player's own model is already wider than that: `LocalPlaybackAsset` has a list of `LocalAudioTrack` (path, language, label). Nothing fills it with separately downloaded files today.

Each extra language costs about 48 MB for 50 minutes of video.

## Decision

A Library item holds one video, the original audio, any number of extra audio languages, and subtitles.

- **The original is always kept.** Every download includes the original audio. It cannot be deselected when adding and cannot be removed later. It is the player's fallback whenever another track is missing or unreadable.
- **Chosen per video.** There is no app-wide language setting. After a link is analysed, the Add screen shows an audio summary (for example "Audio: Original (Korean), English") and a button that opens the language sheet.
- **Language sheet.** A sheet over the current screen lists the original first, ticked and locked, then each other language the source offers with its name and download size. The list scrolls; this is the exception to ADR 0005 recorded below. The sheet's confirm action and the total size of the selection stay fixed outside the scrolling list. Closing the sheet with Back keeps the previous selection.
- **Changeable later.** A Library item offers the same sheet. Ticking a language downloads only that audio file; the video is not downloaded again. Unticking a language deletes its file. Adding needs a network connection and a fresh analysis of the link, because the source's media links expire, so a language can be added only while the source still offers it.
- **Switchable while watching.** The Player's Audio control lists the original and every downloaded language. Switching keeps the position, the play/pause state, the speed and the subtitle choice. The choice is remembered per item. As with speed and subtitles (ADR 0006), the Audio control stays on the portrait Player and is not added to fullscreen.
- **Failures are per language.** If an extra language fails to download, the item is still added and plays with the original. The failed language shows on the Downloads screen and can be retried.
- **Rules that already apply to downloads apply to each language.** Extra languages count in the size shown before download and in the free-space check, and follow the Wi-Fi-only setting.
- **Format.** An extra language uses the same audio format choice as the original where the source offers it, and otherwise the closest compatible one.

### Boundaries

- The generic model describes an audio track by a stable track id, a language, a display name and whether it is the original. How a provider marks dubs stays inside its `MediaSource` adapter (ADR 0003). The direct-link source reports only an original, so its items show no language button.
- The Rust core owns the list of tracks, the plan, the files and their validation. Android owns the sheet, the Audio control and playback. The FFI stays coarse: analysis returns the track list, the download request names the chosen track ids, and one call each adds and removes a language on an existing item.
- Extra audio files live beside the item's other assets under `items/{item_id}/audio/`, named by track id, not by language, because two tracks can share a language.

## Amendment to ADR 0005

ADR 0005 allows scrolling only for naturally unbounded collections, and in practice that has meant the Library and Downloads lists. The list inside the language sheet is added as a third scrolling list. Nothing else changes: the Add screen and the Library item view keep their fixed regions, the sheet is opened only by an explicit button, and its confirm action never scrolls out of reach.

## Accessibility

Each row in the sheet is at least 48 dp and labelled for TalkBack with the language name, its size and whether it is selected. The locked original says why it cannot be unticked. Selection is not shown by colour alone.

## Testing

- Core: fixture tests for a source response with several audio tracks (tracks kept with language, name and original flag; two tracks sharing a language; a plan with the original plus chosen languages; adding and removing a language on an existing item; the original cannot be removed; a failed language leaves a playable item). Downloads run against the local HTTP fixture server, not live YouTube.
- Android unit: sheet state (original locked, sizes summed, Back keeps the previous selection) and the Audio control's labels and order.
- Instrumented: switching language during playback keeps position and play/pause state; removing the language that is playing falls back to the original.
- Goldens: the Add screen's audio summary, the sheet with a short list and with a list long enough to scroll, and the Player's Audio control with several languages. The owner reviews the screenshots before any hash is pinned.

## Consequences

- `DownloadPlan`, the item's stored assets and the generated Kotlin bindings change. Existing Library items are read as "original only" and need no migration step.
- `docs/PORTRAIT_UI_POLICY.md` and the portrait rule in `CLAUDE.md` gain the language sheet as a scrolling list when the sheet is built.
- The Add screen's existing single audio choice ("Audio choices" in `DownloadSetupCard.kt`) is replaced by the summary and the sheet.
- The sheet and the Add screen are redrawn by the planned UI revamp, so they are designed as part of it, not before it.

## Out of scope

- An app-wide default or preferred language.
- Saving a video's audio as a separate file (MP3 or M4A). It needs its own decision.
- Any change to subtitles.

## Open points

- **Player mechanism.** A spike must show that Media3 can merge one video file with several separate audio files and switch between them without interrupting playback. If it cannot, the fallback is to combine the audio tracks into one file after download, which the player already handles (tracks inside a file, commit `61595a0`); that would need its own decision before building.
