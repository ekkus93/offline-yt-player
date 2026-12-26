# TODO: UI redesign and audio languages

Written on 2026-12-25 from the open items in three documents. Those documents stay the reference for the details:

- `docs/HANDOFF_2026-12-24_SESSION_END.md`
- `docs/UI_UX_SPEC_2026-12-23.md`, sections 7 and 8
- `docs/adr/0008-multiple-audio-languages.md`, Progress and Open points

This list covers only the Marquee redesign and several audio languages per video. The test-coverage checklist is separate (`docs/TEST_COVERAGE_EXPANSION_TODO_2026-11-19.md`).

Check an item only with evidence: the commit, the test and where it ran. "Owner" marks an item only the owner can do or decide.

## 1. After the push of 2026-12-25

The work was pushed on 2026-12-25 (`b4b1c08`). CI had seen none of it before.

- [ ] Every workflow for `b4b1c08` finishes green.
- [ ] The golden lane passes on CI's emulator with the pinned hashes. If it renders differently, show the owner CI's screenshots before adding a second hash.
- [ ] Count how many tests of `Rmd1502SplitAvOfflineInstrumentedTest` actually run on CI's API 29. On the API 36 emulator 3 of its 4 skip, and the smoke lane only fails a class when every test skips.

## 2. Owner checks by hand on the A54

- [ ] Owner: confirm the behavior changes listed in the spec's section 7 ("What the built app does differently from before"), one by one.
- [ ] Owner: try switching audio language while watching. The picture holds on its last frame for about 0.2 to 0.8 s. Decide whether that is acceptable.
- [ ] Owner: download a real video with several languages, add a language later and remove one. Against a live source this has not been tried. Live YouTube needs the owner's OK each time.
- [ ] Owner: check how the original language is recognized on a real auto-dubbed video. So far checked against fixtures only.
- [ ] Owner: TalkBack pass over the rebuilt screens.
- [ ] Owner: the phone's real font size setting at large sizes, including the scrolling pages at 1.3x and above.
- [ ] Owner: the A54 hardware sign-offs that were already open before this work.

## 3. Decisions for the owner

- [ ] Audio export (spec section 8, item 3). The app already offers an "Audio only" quality. Is saving audio as a file still wanted, must it be MP3, and where does the file go?
  - 2026-12-25: partly decided (`docs/adr/0009-audio-export.md`). Export is wanted, as MP3 or the original format, saved where the viewer picks. The MP3 encoder waits on the owner's listening test and a run on the A54. Nothing is built.
- [ ] Whether the spec replaces sections 2 to 7 of the original spec or sits beside them (spec section 8, item 6), and whether it leaves draft status.
  - 2026-12-26: the owner decided that `docs/UI_UX_SPEC_2026-12-23.md` is no longer a draft and is the reference for the UI; where it and older documents disagree, it wins. Sections 1 to 7 were rewritten to match the built app.
- [ ] A dub longer than the video: playback ends when the audio ends, so the last frame stays up for the difference. Accept, or end at the video's length?
- [ ] Seamless language switching: keep the reload, or build something smoother. Loading every audio file at once measured about 0.13 to 0.35 s on a bare player and still rebuffers. This also settles the "Player mechanism" open point in ADR 0008.
- [ ] Whether a damaged library should offer "Retry recovery" as the mockup shows. The recovery rules give only export, support and reset for that case.
  - 2026-12-26: decided, no. Retry is only for temporary conditions; a damaged library offers export, support and reset. The mockup's button is superseded (UI spec section 4, "Recovery").

## 4. Known gaps in the built screens

- [ ] Downloads rows show a tinted placeholder: the row data carries no thumbnail.
- [ ] Add shows placeholders where thumbnails would go.
- [ ] A queued download looks like a download at 0 B on an allowed network.
- [ ] Subtitles cannot be added or removed after download, so that row on Video details is static.
- [ ] "Subtitles add less than 1 MB." is fixed wording with no size data behind it.
- [ ] The Downloads badge on the navigation bar covers much of its icon.
- [ ] The message "Downloading German audio. See Downloads." can vanish at once when the download is very short.
- [ ] Language sizes are approximate when the viewer picks an original audio format in another container: only one size per language crosses to the app.
- [ ] Plain Retry on a language download reuses the old links and fails once they expire. The app works around it by calling `add_audio_language` for fresh links; other retries in the app have the same limit.

## 5. Tests and CI

- [ ] Run `LibraryAddAudioLanguageFixtureSourceInstrumentedTest` in CI. It needs a lane that builds the Android core with `--features fixture-sources`; on a default build the class skips.
- [ ] Decide which existing device classes join CI's smoke lists (longer CI). Not listed today, for example: `PlaybackServiceMediaButtonStartInstrumentedTest`, the download-service stop-race test, `PlayerAudioLanguageInstrumentedTest`, `CollectionScreensInstrumentedTest`.
- [ ] Rerun on the A54 (Android 17) the two changes that have only run on emulators: the Diagnostics list fix (`eba6d0e`) and the fixture-source test split (`999a923`).
  - 2026-12-26: use `scripts/run_a54_acceptance.sh`, without and with `--fixture-core`. The other runners uninstall the real app and delete its Library.
- [ ] Audio languages across Android process death. The end-to-end test covers everything else.
- [ ] Diagnostics: dragging the list while a video's details load, and a TalkBack scroll during load. Both untested.
- [ ] Measure the Player's first frame on a release build. Debug build on the A54: about 490 ms against 440 ms before the rebuild.

## 6. Documents to bring up to date

- [ ] The handoff still says nothing is pushed and that the Rust suite was last run by an agent. Both are out of date as of 2026-12-25.
- [ ] The spec's section 7 still says the Player's first frame was "not measured on a phone" and gives the device results from before the late additions.
- [ ] ADR 0008's "Player mechanism" open point describes a spike; switching is built by reloading. Reword it once the owner decides on seamless switching.
