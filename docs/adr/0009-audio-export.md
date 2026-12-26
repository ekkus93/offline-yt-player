# ADR 0009: Exporting a saved video's audio as a file

Status: proposed, partly decided. The owner decided the points under "Decision" on 2026-12-25. The MP3 encoder is **not** chosen. Nothing described here is built.

## Context

The app downloads a video for watching inside the app. Its settings offer "Audio only" as a default quality, but no source offers a quality of that name today (checked 2026-12-26): YouTube offers video heights, so the app cannot download only a YouTube video's audio; a direct link to an audio file is offered as "Original audio file". Either way the download goes into the Library and does not give the viewer a file to use elsewhere.

Export is a different thing: it makes an audio file from a video that is **already saved**, for use outside the app. ADR 0008 left it out of scope ("It needs its own decision"), and `docs/UI_UX_SPEC_2026-12-23.md` listed it as open (section 8, item 3).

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

## Open

- **The encoder.** It waits on the owner's own listening test and on a run on the phone's arm64 CPU.
- MP3 bit rate, and which other formats, if any.
- How the stored audio is decoded for MP3, and how "original format" is produced for a video whose audio is inside its video file.
- File names, tags, progress, cancel and errors, and the screen it is started from.

## Release

Choosing or shipping an encoder is not a distribution approval. The legal and policy release gate stays human-only.
