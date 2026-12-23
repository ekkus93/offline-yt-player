# ADR 0007: Direct media links as a second source

Status: accepted (decided 2026-12-13, see `docs/YOUTUBE_STREAMING_ONLY_DECISION_BRIEF_2026-12-13.md`, options A + D). Update 2026-12-23: the YouTube adapter now also asks YouTube as the `visionos` client and works for most videos again; direct links remain a second source (see the update at the end of that brief).

## Context

YouTube currently returns streaming-only formats for many videos, so the YouTube adapter often has nothing it can download. The app shows an honest error for that case (option A). To keep the app useful, the owner also chose option D: add a source that does not depend on YouTube. ADR 0003 already requires every provider to sit behind the Rust `MediaSource` contract, so a new source needs no change to the library, download engine or player.

## Decision

The Rust core gains `DirectLinkSource` (`core/src/direct_link_source.rs`, provider id `direct-link`). `SourceRegistry::production()` registers YouTube first and the direct-link source second. Android analyzes every link through `FfiProductionSourceService`, which dispatches through that registry.

- **What it claims.** An `http` or `https` URL with a host and no embedded credentials whose last path segment ends in `.mp4`, `.m4v`, `.webm`, `.m4a` or `.mp3` (any case; query and fragment ignored). The check is offline, so a link that is not a media file is rejected before any request, as before. YouTube hosts never take this path.
- **Local network.** Hosts on the local network and plain `http` are allowed, so a person can download from their own NAS or media server.
- **Probe.** Analyze sends a `HEAD` request (or a one-byte ranged `GET` when the server refuses `HEAD`) and accepts the response only if its content type is missing, `video/*`, `audio/*`, `application/mp4` or a generic binary type. An HTML page or other non-media response is a non-retryable "no compatible format" failure. 5xx, 408, 429 and network errors are retryable. Size comes from `Content-Length` or the `Content-Range` total.
- **What it offers.** One format and one quality choice, "Original file" (or "Original audio file" for `.m4a`/`.mp3`). The file is downloaded unchanged; no transcoding or muxing (ADR 0004).
- **Identity and paths.** The media id is a short SHA-256 of the URL and the title comes from the file name, so signed query tokens never appear in ids, titles or file paths. The job id is still the full source URL, as for YouTube; diagnostics already redact queries.
- **Android.** `SupportedUrlPolicy` accepts the same links (its extension list is checked against the Rust list by a unit test) and passes them through unchanged; YouTube links keep their canonical rewrite. Share intents accept them too. Generic text no longer says YouTube only, and the setup screen labels the source "Direct link".

## Not in scope

File import from device storage, playlists or folder listings, HLS/DASH manifests, cookies or authenticated links, and formats outside the five listed. Each would need its own decision.

## Security and privacy

A shared or pasted link can make the app contact any host the device can reach, including local-network hosts. That is the intended behaviour and matches what a browser download does. Requests carry no cookies or credentials, URLs with userinfo are rejected, redirects are bounded by the existing provider limit, and the content-type check runs on the final response.

## Testing

- Rust: claim rules offline, video and audio resolution, generic binary content types, HTML rejection, the `HEAD`-refused range fallback, final versus retryable HTTP failures, unreachable hosts, title fallbacks, and an end-to-end enqueue, download and library import against a local fixture server (`core/src/direct_link_source/tests.rs`). FFI: the production service routes direct links and still rejects unclaimed URLs offline.
- Android unit: URL policy, share parsing, extension parity with Rust, provider label.
- Instrumented (required smoke): `DirectLinkSourceGatewayInstrumentedTest` analyzes video and audio links through the packaged gateway against a loopback server and checks that a non-media link is rejected.
