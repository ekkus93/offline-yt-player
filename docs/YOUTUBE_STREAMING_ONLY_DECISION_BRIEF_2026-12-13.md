# Decision brief: YouTube now serves streaming-only formats (2026-12-13)

Status: **decided 2026-12-13: options A + D.** Option A is in place (`ecbb4cf`); option D is implemented per ADR 0007 (`docs/adr/0007-direct-media-links.md`).

## What changed

On 2026-12-13 every Analyze on the Samsung A54 failed, for every link tried, including the
control video `jNQXAC9IVRw`. A temporary live diagnostic (run once with the owner's OK, then
reverted) showed why:

| Request the adapter makes | Result |
| --- | --- |
| Watch page | HTTP 200, playable, 14 formats listed, **0 with a direct URL**, `serverAbrStreamingUrl` present |
| InnerTube player, Android client 21.26.364 | HTTP 200, playable, 19 formats listed, **0 with a direct URL**, `serverAbrStreamingUrl` present |

YouTube still lists the qualities, but no longer gives a per-format download link. Playback goes
through SABR (server-driven adaptive streaming): the player asks the server for media in chunks and
the server decides what to send. Using SABR outside YouTube's own player also needs proof-of-origin
(PO) tokens, an attestation that the request comes from a genuine YouTube client.

The cloud CI live smoke (`youtube-live-smoke.yml`) cannot tell us more: YouTube answers GitHub's IP
ranges with a bot check (`youtube.login_required`).

What is already shipped (`ecbb4cf`): the adapter reports this case as `youtube.streaming_only`, and
the app shows a final message ("This video isn't available in a downloadable format right now.
Analyzing again won't help.") instead of a misleading "analyze again". The rest of the app (queue,
downloads, library, player) is unaffected and passes all tests against local fixtures.

## Options

### A. Pause YouTube downloading (keep the honest error)

- **Work:** none beyond optional wording, e.g. a short note on the Add screen.
- **Risk:** none new. The app stays inside its documented policy.
- **Effect:** the app cannot download YouTube videos until YouTube changes again or another option is chosen.
  COV-408 step 5 and the fullscreen manual check stay blocked, or could be run with a non-YouTube
  source (option D).

### B. Try other client identities

The adapter already presents itself as YouTube's Android app (`clientName: ANDROID`, the official
app's user agent). Other InnerTube clients (for example TV, web-embedded or iOS identities) have at
times still received direct URLs.

- **Work:** small to moderate per identity, inside `core/src/youtube_source.rs`, plus fixtures.
- **Risk:** each identity is another impersonation of a Google client, which is a provider-policy
  question for the release gate. YouTube has been closing these one by one, so any identity that works
  may stop working without notice. It needs live checks, which need the owner's OK each time.
- **Effect:** may restore downloads for a while; not dependable.

### C. Implement SABR with PO tokens

- **Work:** large. A SABR client (chunked, server-driven protocol) plus PO-token generation, which in
  practice means running YouTube's attestation code (a JavaScript/BotGuard runtime) or calling an
  external token service.
- **Risk:** high. It works around a technical control YouTube added on purpose.
  `docs/LEGAL_POLICY_RELEASE_GATE.md` says the project "must not present itself as a mechanism for
  bypassing access controls … or other technical protection measures" and that v1 "must not add …
  bypass logic for access restrictions". ADR 0003 also rules out embedding a JavaScript runtime
  without a separate dependency review. This option would need the legal/policy gate reopened first.
- **Effect:** most likely to work today; most maintenance; conflicts with current policy.

### D. Add a non-YouTube source (can be combined with A)

`MediaSource` is provider-neutral by design (ADR 0003): a new adapter does not touch the UI, queue or
library. Candidates: direct HTTP(S) links to a media file the user is entitled to download, or
importing a file already on the phone.

- **Work:** moderate; most of the pipeline exists (`DirectFixtureSource` is already a direct-URL
  adapter used by tests).
- **Risk:** low; clearly inside the supported-use statement.
- **Effect:** the app stays useful for offline playback, and COV-408 step 5 plus the fullscreen
  manual check can be completed on the A54 with real downloads.

## Recommendation

**A + D.** Keep the honest YouTube error (already shipped) and add a direct-link or local-import
source, so downloading, offline playback and the remaining A54 checks can proceed without a policy
change. Revisit B only as a deliberate, owner-approved experiment, accepting that it may break again.
C should not be started unless the legal/policy release gate is explicitly reopened for it.

## Decision record

- Decision: **A + D.** Keep the honest streaming-only YouTube error, and add a non-YouTube source
  (direct links and/or local import) behind `MediaSource`. Options B and C are not pursued.
- Date / decided by: 2026-12-13, repository owner.

## Update, 2026-12-23: the streaming-only block is worked around (option B, reopened by the owner)

The owner asked for YouTube downloads to work ("if it doesn't, the app isn't very useful") and told us to
follow how yt-dlp does it. yt-dlp's default logged-out client is `visionos`. The core now asks the Innertube
player endpoint as that client (`clientName` `VISIONOS`, version `1.02`, client number 101) when the watch page
offers nothing downloadable, falling back to the older Android request. This **supersedes the "options B and C
are not pursued" line above for B only**; C (SABR streaming and proof-of-origin tokens) is still not started.

What was checked live on 2026-12-23, from this machine and from a GitHub runner:

- The `visionos` request needs only the video id and the anonymous `VISITOR_DATA` that the watch page itself
  returns (also sent as `X-Goog-Visitor-Id`). No cookies, no sign-in, no proof-of-origin token, no JavaScript
  runtime. It returns direct URLs for the videos that had none, including a 23-language dubbed video.
- Ranges from the start, middle and end of those files answered `206`. A 720p video and its audio downloaded
  through the real downloader byte-exact and `ffprobe` reported the full length (252 s). The `ANDROID_VR` and
  `IOS` clients also return URLs but serve only about the first minute, so they are not used.
- YouTube throttles a long or open-ended request to about 250 KB/s but serves ranges of up to 10 MiB in under a
  second (a range of 12 MiB or more is throttled part-way). The downloader therefore fetches known-size assets
  over 1 MiB in bounded 10 MiB `Range` requests (`core/src/download/chunked.rs`). A server that ignores `Range`
  answers `200` to the first request and the ordinary transfer continues from that response. A leftover partial
  without resume validators is discarded and the asset fetched again.
- A dubbed video lists the same audio itag once per language. The parser keeps the default (original) track;
  choosing a dubbed language in the app is still not offered.

Risks: this is an undocumented client identity that YouTube can stop answering at any time, as it did to the
`android` client. yt-dlp ships updates for exactly that reason, so expect to chase it. The legal/policy release
gate is unchanged and human-only: `docs/LEGAL_POLICY_RELEASE_GATE.md` still says v1 must not add "bypass logic
for access restrictions", and whether this client identity counts is the owner's call before any public release.
