# ADR 0009: Exporting a saved video's audio as a file

Status: adopted; v1 built 2026-12-30 (core `4961bdd`, Android `cb07f7c`); the owner confirmed the v1 scope below the same day, and the owner-hand phone check is the remaining open item. The owner decided the points under "Decision" on 2026-12-25, and the encoder, bit rate and decode approach on 2026-12-30 ("Decisions of 2026-12-30" below).

## Context

The app downloads for watching and listening inside the app. Its "Audio only" quality (every source with separate audio, since 2026-12-26, commits `461113f` and `b380cc1`) downloads just the audio of a **new** video, in its original format; a direct link to an audio file is offered as "Original audio file". Either way the download goes into the Library and does not give the viewer a file to use elsewhere.

Export is a different thing: it makes an MP3 or original-format audio file from a video that is **already saved**, for use outside the app. ADR 0008 left it out of scope ("It needs its own decision"), and `docs/UI_UX_SPEC_2026-12-23.md` listed it as open (section 8, item 3).

## Decision

Decided by the owner on 2026-12-25:

- Exporting a saved video's audio as a file is wanted.
- MP3 is required. Other formats may be offered too.
- Besides MP3, export offers the audio in its original format, with no re-encoding.
- The viewer chooses the save location each time, through the system file picker.
- A video with several audio languages exports the language currently selected for it.
- A permissively licensed MP3 encoder is preferred over LAME (LGPL).

## Encoder trial (2026-12-25)

A trial looked at `rusty_mp3` 1.8.1, a pure-Rust encoder under Apache-2.0 with no runtime dependencies (its `src/dmath/` is copied from Rust `libm` under MIT, whose license must go into the app's notices). The trial recommended adopting it, pinned to that version, behind a wrapper. That is the trial's recommendation, not a decision. The figures below are that trial's measurements and estimates; its report and listening pack are working files outside the repository (`tmp/mp3-trial/`).

- **Quality, machine estimates only; nobody has listened.** Means over 6 real 20 s clips, 48 kHz PCM input, rusty_mp3 against LAME. PEAQ ODG (a third-party, uncertified port of the basic model, and the tool upstream tuned against): -0.50 against -0.45 at CBR 128 (worst clip -1.20 against -0.90), 0.02 against 0.06 at CBR 192. ViSQOL (audio mode, mono): 4.47 against 4.55 at CBR 128, 4.59 against 4.66 at CBR 192. All source material was 44.1 kHz, so the 48 kHz inputs were upsampled.
- **Speed, single thread, 20 minutes of 48 kHz stereo,** on a heavily loaded host (load average 7 to 13, so rough): 104x real time at CBR 192 on the x86_64 host, pinned to one core; 91x at CBR 192 on the x86_64 emulator. Peak memory of the streaming encode: 2.5 to 2.8 MB host, 3.7 to 4.0 MB emulator.
- **Size added** to a stripped `cdylib` with the default release profile: +276 KB on aarch64-linux-android, +363 KB on x86_64-linux-android.
- **arm64 was built, never run.** The x86_64 emulator's output was byte-identical to the host's.
- **Provenance:** a screening found no evidence of code copied from LAME or Shine. It was not an audit.

The trial suggested CBR 192 as the default. The owner has not decided a bit rate.

## Hazards a wrapper must cover

Found by the trial:

- More than two channels are truncated to the first two, with no downmix. A 5.1 source would lose the center (dialogue) channel, so the app must downmix first.
- A change of sample rate part way through is silently accepted and encoded at the first rate. Odd settings are also accepted silently: an unsupported CBR value snaps to the nearest legal one, and a channel count of 0 is treated as mono. 88.2 and 96 kHz are refused, and there is no resampler.
- VBR files are 10 to 16% larger than LAME's at the same quality setting.
- The project is very young (repository created 2026-06-24, 8 releases in the 9 days up to 1.8.1, essentially one maintainer), and serious encoder bugs were fixed as recently as October 2026. Pin the exact version and test again on every update.
- It writes no ID3 tags; title and artist would be the app's job.

## Decisions of 2026-12-30

The owner adopted the trial's recommendation and waived the checks it was waiting on:

- **Encoder: `rusty_mp3`, pinned `=1.8.1`**, behind a wrapper that closes the hazards above. The wrapper validates the sample rate, channel count and CBR bitrate up front and refuses anything illegal (the encoder itself snaps silently), refuses a change of sample rate or channel count part way through, refuses 0 or more than 2 channels instead of truncating, and returns the file with the completed LAME Info/Xing tag frame first, so output is gapless and seekable without the caller rewriting a packet.
- **Bit rate: CBR 192 kbps default.** 192 kbps is not a legal MPEG-2/2.5 Layer III bitrate, so below 32 kHz the default is the largest legal value, 160 kbps.
- The owner **waived the listening test**; the trial's machine estimates are the adoption basis. The trial built arm64 but never ran it, so the first arm64 runtime evidence will be the feature build on the A54.

## Decode and encode approach

Decoding happens on the Android side, encoding in the core:

- The app decodes the selected audio track to 16-bit little-endian PCM with the platform decoder (MediaCodec through Media3), which handles both stored formats — AAC in m4a and Opus in webm — natively.
- There is no reliable pure-Rust Opus decoder to put in the core (symphonia has no Opus support), and Android decode code must stay out of the core anyway.
- The core exposes a coarse-grained FFI object: construct with a fixed format (sample rate, channels, CBR bitrate), push PCM chunks, and `finish` returns the complete MP3 file bytes. PCM is streamed in chunks; v1 buffers the finished MP3 in memory (about 1.4 MB per minute of audio at 192 kbps) before the app writes it to the picked file.

## v1 scope (recorded and owner-confirmed 2026-12-30)

- **Original format** export applies when the selected audio is a standalone audio file (the item's audio file or an extra-language track): the file is copied with no re-encoding. When the audio is inside a combined video file, v1 offers MP3 only. The owner confirmed this scope on 2026-12-30.
- Export is started from the video details page; the viewer picks the save location with the system file picker (decided 2026-12-25).
- The file name comes from the video title. v1 writes no ID3 tags; tagging is follow-up work.
- Which other formats, if any, beyond MP3 and the original-format copy: not decided; v1 ships those two.

## Built (2026-12-30)

v1 is implemented and verified on the x86_64 emulator (`ci29`, API 29), not yet on a phone:

- Core (`4961bdd`): `core/src/audio_export.rs` wrapper (11 unit tests) and `core/src/ffi_audio_export.rs` (`FfiMp3Encoder`, `ffi_mp3_default_bitrate_kbps`); `rusty_mp3 = "=1.8.1"`; notices regenerated with the libm-MIT note.
- Android (`cb07f7c`): `export/` package (offer resolution, MediaCodec to PCM decode, export orchestration), the "Save audio" row on Video details, and the export page with progress and cancel. 7 JVM unit tests and 5 instrumented tests pass on the emulator: AAC-m4a, Opus-webm and a combined video's track all produce structurally valid MP3s (sync, Info tag, plausible size), progress reaches the end, and the original-file copy path is covered by the plan tests.
- Not built in v1: ID3 tags, export of a combined video's audio in the original format (MP3 only), and anything beyond the Library screen's lifetime: leaving the Library tab cancels a running export.

## Open

- The owner-hand phone check of the whole flow (follow-up TODO NEXT-43); the first arm64 runtime evidence will come from it. The updated build is installed on the A54 (2026-12-30, `adb install -r`, Library preserved).
- Whether a long export needs the foreground service the downloads use; v1 cancels the export when the viewer leaves the Library tab.
- ID3 tagging (title, artist) as follow-up work.

## Release

Choosing or shipping an encoder is not a distribution approval. The legal and policy release gate stays human-only.
