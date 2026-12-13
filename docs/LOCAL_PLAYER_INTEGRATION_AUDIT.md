# Local Player Integration Audit

## Scope

This note covers the first OYP-901 integration step: constructing a Media3/ExoPlayer instance exclusively from already-local playback assets.

It does not claim the later OYP-902 portrait player screen, OYP-903 lifecycle persistence, OYP-904 MediaSession integration, or OYP-905 offline playback end-to-end qualification.

## Implementation

`PlaybackSessionService` owns the Android player construction boundary: it builds the Media3 `ExoPlayer` behind a `MediaSession`, with a media source factory that merges separate local audio and video files. `PortraitPlayerScreen` validates a `LocalPlaybackAsset` through `LocalPlaybackPolicy`, connects a `MediaController` to the session, sets the local media item with the persisted start position when present, and prepares playback. (An earlier `LocalPlayerController` class held this boundary; it was removed as unused in December 2026.)

The implementation inherits the OYP-802 asset rules:

- remote `http://` and `https://` playback URIs are rejected before player construction;
- single-file assets use a single local Media3 source;
- separate local audio/video assets use the `MergingMediaSource` construction path;
- adaptive audio and video assets must remain distinct local paths.

## Qualification

`LocalPlaybackPolicyTest` now covers the deterministic player-planning seam used by `PlaybackSessionService` and `PortraitPlayerScreen`, including preservation of the persisted start position. Full device/player behavior remains in OYP-905 and OYP-1900.
