# Golden baseline and drift record

2026-12-27. Evidence for NEXT-11 (earlier FIX-18 and FIX-20) of the UI and audio review follow-up. It checks no box.

The test is `ProductionComposeGoldenTest`, run by `.github/workflows/android-smoke.yml` on an API 29 emulator. Each case compares a SHA-256 over the capture's width, height and ARGB pixels with a digest pinned in the tracked Kotlin source.

Two different claims appear below and must not be merged:

- **Hash matched in CI**: a run rendered pixels with the pinned digest. It says nothing about whether anyone looked at the image.
- **Owner approval**: the owner looked at a screenshot and accepted it. Matching hashes are not evidence of this.

## Sources

| Run | Commit | Result | Lines in log |
|---|---|---|---|
| 51782069709 | `b4b1c08270adbe23ffcd44a6f87599d2dbdaca52` | success, 20 cases | 1,195 |
| 51782949885 | `096078c7c72cbf992e8221a04c8ef1434542219a` | failure, 12 of 20 cases differ | 5,023 |
| 52060773937 | `8deeaece4bc1fdd4846863c2f4e37703813d9922` | success, 24 cases | 1,291 |

All three logs were still available on 2026-12-27 (`gh run view <id> --log`, first attempt of each run). GitHub expires logs, so these line numbers may stop being checkable. "Log line" means the line number in that command's output. `096078c` changed only `docs/TODO_UI_AND_AUDIO_LANGUAGES_2026-12-25.md` relative to `b4b1c08`, so both runs built the same app and test with the same pins.

## Screen inventory

24 cases. "Added in" is the commit that added the case, with its commit date.

| # | Case | Screen | Added in |
|---|---|---|---|
| 1 | `library_empty` | Library, nothing saved, light | 6d21f1d (2026-09-26) |
| 2 | `library_populated` | Library with Continue watching and rows, light | 6d21f1d (2026-09-26) |
| 3 | `add_invalid` | Add, rejected link | 6d21f1d (2026-09-26) |
| 4 | `add_resolved` | Add, resolved video, light | 6d21f1d (2026-09-26) |
| 5 | `download_setup` | Add, Subtitles page (test `golden_download_setup_options`) | 6d21f1d (2026-09-26) |
| 6 | `downloads_active` | Downloads, active/paused/completed, light | 6d21f1d (2026-09-26) |
| 7 | `downloads_failure` | Downloads, failed/completed/canceled, light | 6d21f1d (2026-09-26) |
| 8 | `player` | Portrait Player, light | 6d21f1d (2026-09-26) |
| 9 | `settings_hub` | Settings list, light | 6d21f1d (2026-09-26) |
| 10 | `smallest_portrait` | Library, one row (`golden_smallest_supported_portrait`) | 6d21f1d (2026-09-26) |
| 11 | `large_font_library` | Library at 1.3x font | 6d21f1d (2026-09-26) |
| 12 | `large_font_settings` | Settings list at 1.3x font | 6d21f1d (2026-09-26) |
| 13 | `library_populated_dark` | Library, populated, dark | b58f6a3 (2026-12-12) |
| 14 | `add_resolved_dark` | Add, resolved video, dark | b58f6a3 (2026-12-12) |
| 15 | `downloads_active_dark` | Downloads, active, dark | b58f6a3 (2026-12-12) |
| 16 | `downloads_failure_dark` | Downloads, failed, dark | b58f6a3 (2026-12-12) |
| 17 | `player_dark` | Portrait Player, dark | b58f6a3 (2026-12-12) |
| 18 | `settings_hub_dark` | Settings list, dark | b58f6a3 (2026-12-12) |
| 19 | `player_fullscreen` | Fullscreen Player, controls shown | abc1078 (2026-12-13) |
| 20 | `player_fullscreen_hidden` | Fullscreen Player, controls hidden | abc1078 (2026-12-13) |
| 21 | `add_audio_summary` | Add summary with three audio languages | e569349 (2026-12-25), first pinned b183e67 |
| 22 | `add_audio_languages_short` | Audio languages page, short list | e569349 (2026-12-25), first pinned b183e67 |
| 23 | `add_audio_languages_long` | Audio languages page, scrolled long list | e569349 (2026-12-25), first pinned b183e67 |
| 24 | `player_audio_languages` | Player with stored audio languages | e569349 (2026-12-25), first pinned b183e67 |

## The 20-pair baseline: `b4b1c08`, run 51782069709

Every pin at `b4b1c08` equals the digest the run printed, so one column serves for both.

| Case | Pinned at `b4b1c08` and printed by run 51782069709 | Log line |
|---|---|---|
| `library_empty` | `5b97acb6e5d74c5e4f115dc71bb5d7913689bdccd10de081e9e7275f1bb3560e` | 1140 |
| `library_populated` | `ccd3b8dfd8b681e6a0e63bf8d9fb4657f82d3c6a425483392afd00adb1d2fa84` | 1141 |
| `add_invalid` | `b991606f7b2f45b12145810766c8ea03ab5eb7140b76739f39d38a67bbcd43f7` | 1142 |
| `add_resolved` | `aa25b7da5c891b8ba6c1183c37c57df06e30768fafab86b20235dbbf94a19f9d` | 1143 |
| `download_setup` | `b6ff7e1e15d5e34829aae6f13a2c0e89ef1c5f44ee2ebafde521672b7e9eb59b` | 1144 |
| `downloads_active` | `47a72b1a4f632ac758310896e6ed69ecf9714e0b4563aebfcc93610a9326b9c4` | 1145 |
| `downloads_failure` | `f56aba566f61eb0d1683687cf6257505a4f0946de869cde17cb2f48131281ce6` | 1146 |
| `player` | `a512e014ad474cbab4499d541de05346b1eaae8b753d3d5f46f22b593f5c7a83` | 1147 |
| `settings_hub` | `a68cc7567ef4882bdd48cc33d33843bc3e1c0c809b0e87d7a5adb2bc1cdd276c` | 1148 |
| `smallest_portrait` | `3ed5f9fcbf0d71b9d6bbb9da2cad15f15ff660282ec3f48c7c6cf05346214308` | 1149 |
| `large_font_library` | `e7c9287fde8983b149af7ff7c62ef6ae776bbbe06319256013ba1fae9cf18d2c` | 1150 |
| `large_font_settings` | `91bca90a1034e9b9fcf3812f4234f8358629212317c1c8b34c2e60daa58e51fd` | 1151 |
| `library_populated_dark` | `c4e590ce4e5b4a942ff0963e3d4dc8721918dfcb5baae4e45bc45710d7d48e9e` | 1152 |
| `add_resolved_dark` | `2433c0eb4b45f255ea6e0ac0f0458ed98034809e6e8611a67242daef5ce72254` | 1153 |
| `downloads_active_dark` | `4f24c478230a8d72b1c412600866795ca21ec021abbf73c64e54566e4c44d09e` | 1154 |
| `downloads_failure_dark` | `5802c3241c61693a7982801ce26ed0bfde2a132737684fc454f488a0472f045c` | 1155 |
| `player_dark` | `1f1aaee4138dfd8e9f6c2967bffcb490163fef8f6d2b70c92b7cb4e67c3f851f` | 1156 |
| `settings_hub_dark` | `f7566f0d3ab0d2c4ef786c201d3a0d1469127b78e654d7ed3fa45944ad716216` | 1157 |
| `player_fullscreen` | `4ca7362a4730e89f92c04b8874d75b186b38dd51d4af2d128695dd5a5445b6b4` | 1158 |
| `player_fullscreen_hidden` | `95690d70db37deb20d39b15cc3e4f284368603c738e6c1003d7b18f02c40a27f` | 1159 |

## The 12 discrepancies: `096078c`, run 51782949885

The other 8 cases matched their pins. The "expected" digests are the baseline above.

### Six with a recoverable CI image

| Case | Expected (pinned) | Actual on CI | Log line | CI image |
|---|---|---|---|---|
| `add_invalid` | `b991606f7b2f45b12145810766c8ea03ab5eb7140b76739f39d38a67bbcd43f7` | `5d298a0e9a7cf8c2c555b67c69c02cf96c00cb71d80637c406a5629fbb73eae2` | 1272 | recovered |
| `add_resolved` | `aa25b7da5c891b8ba6c1183c37c57df06e30768fafab86b20235dbbf94a19f9d` | `e6dde65494f1c6a29b9f2294fc86ec322f94ce705680964d2b3cf1b81a00da02` | 1274 | recovered |
| `add_resolved_dark` | `2433c0eb4b45f255ea6e0ac0f0458ed98034809e6e8611a67242daef5ce72254` | `0151b2cc697f568e382b22f47ae67f5e8741fadaac952e832a5bc31762b8f8f0` | 1276 | recovered |
| `download_setup` | `b6ff7e1e15d5e34829aae6f13a2c0e89ef1c5f44ee2ebafde521672b7e9eb59b` | `53ef7cea62e35c4d94c231881627c452248b98bc5b839c8283e58de06696c3b7` | 1280 | recovered |
| `downloads_active_dark` | `4f24c478230a8d72b1c412600866795ca21ec021abbf73c64e54566e4c44d09e` | `9f47ad5cac8634c5c1dc4f52d9f1414ac9922a9edc66d070ebf57e7b581990f7` | 1278 | recovered |
| `downloads_failure` | `f56aba566f61eb0d1683687cf6257505a4f0946de869cde17cb2f48131281ce6` | `863c9e00ae6100006fa60a05f05643e75196cea8af31fad8836cfa2531dceddc` | 1282 | recovered |

The log carries each of these PNGs in base64 with its length and file SHA-256. `scripts/golden_pixel_diff.py rebuild-v1` rebuilt all six; each file matched the logged file SHA-256 and each decoded raster matched the logged actual digest.

No CI image of the expected side exists (passing cases are not printed). The expected images used here are local emulator captures whose raster digests equal the pinned digests, so their pixels are the pinned pixels. Their PNG file bytes are not CI's.

Across the six, 24 pixels differ, each by 1 level of 255 in any channel:

| Case | Changed pixels | Positions (x,y in the 320x616 capture) |
|---|---|---|
| `add_invalid` | 3 | 170,164 · 134,229 · 137,234 |
| `add_resolved` | 4 | 141,268 · 292,474 · 26,475 · 288,524 |
| `add_resolved_dark` | 9 | 25,67 · 42,122 · 17,135 · 222,145 · 94,222 · 138,222 · 145,263 · 141,268 · 291,282 |
| `download_setup` | 6 | 115,139 · 260,155 · 168,162 · 206,192 · 295,550 · 290,594 |
| `downloads_active_dark` | 1 | 27,121 |
| `downloads_failure` | 1 | 25,118 |

The images are not committed: the repository tracks design mockups and README screenshots, not golden or diff evidence. They are in the gitignored `tmp/next11/comparisons/<case>/` (`expected.png`, `actual.png`, `diff.png`) of the worktree that produced this record (`.claude/worktrees/agent-a376819647ffb665e/`). `diff.png` is the expected image dimmed, with changed pixels in magenta, at twice the size. File SHA-256 values:

| File | SHA-256 |
|---|---|
| `add_invalid/actual.png` | `36e4993d60b8cd7aa837c233469ee4e371b5a7a8342f8b7dd72a21c0f41fc473` |
| `add_invalid/diff.png` | `40c9aef9e8ce14fecac3516204c909ea6999593f39a67e99bbc5e3826c9c84d9` |
| `add_invalid/expected.png` | `89698c884d586e08f251f4feed235ce7b4467cf08117088de0f37c4f4680a748` |
| `add_resolved/actual.png` | `6fe29b0c07d2b42407b094dfa9f2860eae47f4f42aa794a2cd5c6844c07bf789` |
| `add_resolved_dark/actual.png` | `873d32133159ef184e15b82699f4c2eb0d6fe5590a0136d4a4bde93785896eb3` |
| `add_resolved_dark/diff.png` | `0b2a5e889f204f08c68a41d862a0231a8e12e4aca208acc1cc697baf5f841c37` |
| `add_resolved_dark/expected.png` | `5c73e839db3a7c70f3b2adff77a7238172f52bc854b38e3fc757282a2657fade` |
| `add_resolved/diff.png` | `4a8de2089df3c682377c48ef50db3808ca4c6c8e3e2ffa07f18b008b6c542979` |
| `add_resolved/expected.png` | `e26b1891f5f301828eece6b956b1e30542f184dc1da154568f7fc3a19baafed0` |
| `downloads_active_dark/actual.png` | `f48eb0914d19e774f5935fa5a15484dae59d3cd0cce260cf45b156d8335eed47` |
| `downloads_active_dark/diff.png` | `3fa86eff4dc0aea3cd8bba83b700ecea257e0a39f9a6925abc89b5ba9ad65d45` |
| `downloads_active_dark/expected.png` | `e47ea465ca42c25876ea289087e3fbc6a113a9b9af9e8c7132d0acbabc0f39e5` |
| `download_setup/actual.png` | `3b485e42b47cb372a478a4d26e6b3f9370f9b539fe3440dbfb324f5edafefeff` |
| `download_setup/diff.png` | `08c3c85e7ebac9bf8dc98645bc77d395eb88c2bac549f727daae1784df381ade` |
| `download_setup/expected.png` | `67c770e31daae46b3308353373cc127ebda524ff4eda61f2fbb91359c2501c3a` |
| `downloads_failure/actual.png` | `1a9b3eca5722f71b022abb95a451700760655c92fdb8d906e95c247d951827e8` |
| `downloads_failure/diff.png` | `99e831d57438167269127260e8d723a93578b2e4f445a0b8214a389c5f1a8fd2` |
| `downloads_failure/expected.png` | `1ab5bc7f96c4fbb82002952f0277833c96959e169cb728103fcf1920909beb08` |

### Six without any image

| Case | Expected (pinned) | Actual on CI | Log line | CI image |
|---|---|---|---|---|
| `library_populated_dark` | `c4e590ce4e5b4a942ff0963e3d4dc8721918dfcb5baae4e45bc45710d7d48e9e` | `cfdf1dbaaa46499cffe6a52251abda58992afe2e7b4971804196015ce614cb5c` | 1284 | **unknown** |
| `player` | `a512e014ad474cbab4499d541de05346b1eaae8b753d3d5f46f22b593f5c7a83` | `8188e84e722a09bf5373b56a73b9849514d38e1c008db1d7b56441072db5e49c` | 1286 | **unknown** |
| `settings_hub_dark` | `f7566f0d3ab0d2c4ef786c201d3a0d1469127b78e654d7ed3fa45944ad716216` | `bec2cebd2d85e2cbdbbfe4d13f8b543577998ef2818aaf6b568c5319bc327ae9` | 1288 | **unknown** |
| `downloads_active` | `47a72b1a4f632ac758310896e6ed69ecf9714e0b4563aebfcc93610a9326b9c4` | `35fe67e4115fb0aa3f7347730ebcffbe13caed7303f6c753247b38e274c5697d` | 1290 | **unknown** |
| `downloads_failure_dark` | `5802c3241c61693a7982801ce26ed0bfde2a132737684fc454f488a0472f045c` | `bd92d9db19f544fb43da47ad7187539c121b537b5ae660f0212dd4695ab4cc8c` | 1292 | **unknown** |
| `large_font_settings` | `91bca90a1034e9b9fcf3812f4234f8358629212317c1c8b34c2e60daa58e51fd` | `d417704f3024082fe178b853f70623aed0dfd23d614b90aa09c0cc9c81d4c649` | 1294 | **unknown** |

**The CI images for these six are unknown.** The printer at that commit stopped after six (`MAX_GOLDENS = 6`; the log ends `GOLDEN_PNG_SKIPPED count=6`), and artifacts are uploaded only on tag runs. On 2026-12-27 every golden-sized PNG under the main checkout's `tmp/` and each worktree's `tmp/` was decoded and none had any of these six raster digests. How many pixels differ, where, and by how much is therefore not known. The six recovered cases do not establish it.

## Later re-pins

Changes to pinned digests after `096078c`.

| Commit | Case | Old digest | New digest | CI match |
|---|---|---|---|---|
| `b183e67` | `add_audio_summary` | none (new case) | `f418420980f762a18a306bd5a568d408083d5c5e257d43c7ec08dc7f7fff1778` | superseded by `2ddd60c` before any CI golden run |
| `b183e67` | `add_audio_languages_short` | none (new case) | `4e013d086f5a9092158e8d4773f5f2c1fa2b7c87220d7d730c2166baf74aa235` | run 52060773937, line 1253 |
| `b183e67` | `add_audio_languages_long` | none (new case) | `0276e76aaa7a6a23872cc926fd95ee0a8745eb4e0504805acb93e0370a4dcadf` | run 52060773937, line 1254 |
| `b183e67` | `player_audio_languages` | none (new case) | `0bfddf62acd0930f44a28022ac520b893b56a0a619502b3d83afa20c15d3f49d` | run 52060773937, line 1255 |
| `2ddd60c` | `add_resolved` | `aa25b7da5c891b8ba6c1183c37c57df06e30768fafab86b20235dbbf94a19f9d` | `091ece8b33a196cc733c2d9b37f8f01bd4f12403866fc76318db730961eed629` | run 52060773937, line 1235 |
| `2ddd60c` | `download_setup` | `b6ff7e1e15d5e34829aae6f13a2c0e89ef1c5f44ee2ebafde521672b7e9eb59b` | `0bda1de4079901e4fa8c63c0195a7187d24423b8c5f41c3820c81a42a74d33c3` | run 52060773937, line 1236 |
| `2ddd60c` | `add_resolved_dark` | `2433c0eb4b45f255ea6e0ac0f0458ed98034809e6e8611a67242daef5ce72254` | `b650a1297943b2895f32c6fb8871d7eeaa1f8379ac2ae5a85805068ba89df8aa` | run 52060773937, line 1245 |
| `2ddd60c` | `add_audio_summary` | `f418420980f762a18a306bd5a568d408083d5c5e257d43c7ec08dc7f7fff1778` | `444f24ce313bc5748f7366801894c57dc21ca0fa206cbcc02dd3aee2c077e4d8` | run 52060773937, line 1252 |
| `9a088f5` | `downloads_failure` | `f56aba566f61eb0d1683687cf6257505a4f0946de869cde17cb2f48131281ce6` | `a3346bcb43e17a3e3b8d9466e895f2943933cedf1783d44cab5fe9224def4f5a` | run 52060773937, line 1238 |
| `9a088f5` | `downloads_failure_dark` | `5802c3241c61693a7982801ce26ed0bfde2a132737684fc454f488a0472f045c` | `97c8c5d023ecc4b3b1ffecdec46d9fa640bd15651ab5995ea55a901a646ec7c2` | run 52060773937, line 1247 |

`99fd6ad` (wait for the screen to settle before the fullscreen captures), `506aacc`, `2310ae1` and `417ec75` changed the test file after `b4b1c08` without changing a pin that had already been set.

## Owner approvals

Three tracked statements and one commit message record owner review:

- `docs/HANDOFF_2026-12-24_SESSION_END.md`: the pinned goldens were "reviewed by the owner on 2026-12-24". It names no cases.
- `docs/UI_UX_SPEC_2026-12-23.md`, earlier-status note: "as of `2be0269`, 24 golden screenshots are reviewed by the owner and pinned". This is one statement about the set, not a case-by-case record. `2be0269` comes after `9a088f5`, and no pin changed from there to `39035c9` (`417ec75` changed an assertion in the test, not a pin), so it refers to the current pins.
- The status line of the same specification records the owner's acceptance of the document on 2026-12-26. That is acceptance of the specification, not a viewing of images.
- The `9a088f5` commit message: "The owner reviewed and approved the new downloads_failure and downloads_failure_dark screenshots."

The finer breakdown in the table is what the main coordinating session reported to the agent that wrote this document, with approximate dates: 19 hashes (2026-12-24), 2 retakes and 4 hashes (2026-12-25), 4 Add screenshots (2026-12-25/26) and 2 Downloads screenshots (2026-12-26).

Which 19 cases the first approval covered was not reported. The mapping below is an inference: `ea4f824` ("pin the reviewed Marquee Glass golden hashes") changed exactly 19 pins, every case then existing except `player_fullscreen_hidden`. The words "reviewed" in the subjects of `ea4f824`, `b183e67` and `2ddd60c` record that a review happened, not who did it.

| Case | Current pin set by | Hash matched in CI | Owner approval of the current image, by case |
|---|---|---|---|
| `library_empty` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `library_populated` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `add_invalid` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `add_resolved` | `2ddd60c` | 52060773937 | Reported by the main session, 2026-12-25/26 (approximate): the four Add screenshots |
| `download_setup` | `2ddd60c` | 52060773937 | Reported by the main session, 2026-12-25/26 (approximate): the four Add screenshots |
| `downloads_active` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `downloads_failure` | `9a088f5` | 52060773937 | Recorded in the `9a088f5` commit message; also reported by the main session, 2026-12-26 (approximate) |
| `player` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `settings_hub` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `smallest_portrait` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `large_font_library` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `large_font_settings` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `library_populated_dark` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `add_resolved_dark` | `2ddd60c` | 52060773937 | Reported by the main session, 2026-12-25/26 (approximate): the four Add screenshots |
| `downloads_active_dark` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `downloads_failure_dark` | `9a088f5` | 52060773937 | Recorded in the `9a088f5` commit message; also reported by the main session, 2026-12-26 (approximate) |
| `player_dark` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `settings_hub_dark` | `ea4f824` | 51782069709, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `player_fullscreen` | `ea4f824` | 51782069709, 51782949885, 52060773937 | Reported by the main session, 2026-12-24 (approximate): one of 19 hashes (case list inferred) |
| `player_fullscreen_hidden` | `abc1078` | 51782069709, 51782949885, 52060773937 | No case-specific approval before 2026-12-27; approved by name that day (below) |
| `add_audio_summary` | `2ddd60c` | 52060773937 | Reported by the main session, 2026-12-25/26 (approximate): the four Add screenshots |
| `add_audio_languages_short` | `b183e67` | 52060773937 | Reported by the main session, 2026-12-25 (approximate): four hashes, after two retakes |
| `add_audio_languages_long` | `b183e67` | 52060773937 | Reported by the main session, 2026-12-25 (approximate): four hashes, after two retakes |
| `player_audio_languages` | `b183e67` | 52060773937 | Reported by the main session, 2026-12-25 (approximate): four hashes, after two retakes |

### Owner decision, 2026-12-27

The owner viewed all 24 current images on one review page, each labeled with its case name, and approved all of them, including `player_fullscreen_hidden`. The images came from the Android 10 run at `8deeaec`, whose digests equal the current pins. This is a dated, named approval of every case in the table above, and replaces the inferred and missing entries in its last column for the current pins. It says nothing about pins before them.

The same page showed close-ups of the Downloads badge (320 by 640 dp, three text scales, both themes, 1, 9 and 12 failures). The owner accepted the badge as it is, including "9+" touching the top of the download arrow at 2.0x text with Downloads open.

### Second rendering accepted, 2026-12-27

Run 52179921198 at `1a287ef` failed 16 of the 24 cases. Its PNGs, rebuilt from the job log, differ from the approved images in 68 pixels in total, each by 1 of 255 in a color channel. The same app code matched all 24 pins on a local Android 10 emulator.

The owner saw each approved image beside the CI image with every changed pixel marked, and approved the 16 CI images on 2026-12-27. They are pinned as a second accepted digest; any other raster still fails.

| Case | Pixels changed | Second digest | Also drawn by run 51782949885 |
|---|---|---|---|
| `add_audio_languages_long` | 15 | `abd3694097a1e78e4769b7bf220a2b3c345ca8db41a56339987c8c5987a9b1c6` | no |
| `add_audio_languages_short` | 8 | `9641240056da1881da241dad5fb262d6decb79d266e2dc31556af5ea4a265e3f` | no |
| `add_audio_summary` | 5 | `55c58cbb3b27280eb79f9b35869b60e5dc4305a23d5680449a09e08f21f32520` | no |
| `add_invalid` | 3 | `5d298a0e9a7cf8c2c555b67c69c02cf96c00cb71d80637c406a5629fbb73eae2` | yes |
| `add_resolved` | 4 | `73dddaebcc3998dfd128a203fce4fd57d94f622df2f7fa99253f6d129ed91c86` | no |
| `add_resolved_dark` | 9 | `10fafbe810fe4c303619452fe857a6f3fc7a2307ec79fb0ed5b6838a61e38063` | no |
| `downloads_active` | 1 | `35fe67e4115fb0aa3f7347730ebcffbe13caed7303f6c753247b38e274c5697d` | yes |
| `downloads_active_dark` | 1 | `9f47ad5cac8634c5c1dc4f52d9f1414ac9922a9edc66d070ebf57e7b581990f7` | yes |
| `download_setup` | 6 | `bb5d30cc6a16b11590a1584dea549508a1aa8f3a862ea2ac2fb1da16de8f177d` | no |
| `downloads_failure` | 1 | `b06bb6fc00bb0ceaee5a3447c02fa791056fce587dac49f60f2adc102bd9d81b` | no |
| `downloads_failure_dark` | 3 | `dd8f684fa2a7a67995faa4e45a694e5bdee59a84f47bf67019c42afa1bd9cd73` | no |
| `large_font_settings` | 1 | `d417704f3024082fe178b853f70623aed0dfd23d614b90aa09c0cc9c81d4c649` | yes |
| `library_populated_dark` | 2 | `cfdf1dbaaa46499cffe6a52251abda58992afe2e7b4971804196015ce614cb5c` | yes |
| `player` | 5 | `8188e84e722a09bf5373b56a73b9849514d38e1c008db1d7b56441072db5e49c` | yes |
| `player_audio_languages` | 3 | `de030a5977063edc79cb1a0081e9a94de6737ddbcf836252439dfe86bde52d0e` | no |
| `settings_hub_dark` | 1 | `bec2cebd2d85e2cbdbbfe4d13f8b543577998ef2818aaf6b568c5319bc327ae9` | yes |

Seven digests recurring in two runs suggests a second, stable rendering on some of GitHub's machines. The logs do not name the host CPU, so the cause is not proven. If a third rendering appears, consider a comparison that allows a 1-step channel difference instead of a third digest.

## Pin history before `ea4f824`

Before the 2026-12-24 redesign several cases pinned more than one digest ("runner variants"), and pins were replaced many times. Owner approval for those pins has not been recovered here (NEXT-14). `git show <commit>` gives the digests. Listed in history order.

| Commit | Cases whose pinned set changed | Commit subject |
|---|---|---|
| `6d21f1d` | 12: `library_empty`, `library_populated`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `settings_hub`, `smallest_portrait`, `large_font_library`, `large_font_settings` | test: add Compose goldens and layout accessibility gates (#376) |
| `fecfdf4` | 3: `library_populated`, `smallest_portrait`, `large_font_library` | test: accept reviewed library playback explanation goldens |
| `01a5e2b` | 5: `library_populated`, `add_invalid`, `download_setup`, `smallest_portrait`, `large_font_library` | test: accept reviewed setup golden variants |
| `bb50b46` | 1: `add_invalid` | test: accept reviewed add-invalid golden hash |
| `8252f56` | 2: `downloads_active`, `downloads_failure` | test(android): accept reviewed canceled-state goldens |
| `d50d006` | 1: `download_setup` | test(android): pin golden sources at exact head and stop CI-local test rewrites |
| `a734156` | 2: `settings_hub`, `large_font_settings` | test(android): re-pin settings_hub and large_font_settings goldens after 6a0e666 scrollable hub layout |
| `965fadb` | 2: `add_resolved`, `download_setup` | test(android): pin reviewed add_resolved and download_setup goldens |
| `b44db56` | 2: `add_resolved`, `download_setup` | test(android): pin runner-variant add_resolved and download_setup goldens |
| `e6a4f85` | 12: `library_empty`, `library_populated`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `settings_hub`, `smallest_portrait`, `large_font_library`, `large_font_settings` | feat(android): adopt Material 3 theme with Manrope and Material Symbols |
| `0443ddf` | 8: `library_empty`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `settings_hub` | test(android): pin runner-variant goldens for the Material 3 refresh |
| `7cbb10b` | 4: `library_empty`, `library_populated`, `smallest_portrait`, `large_font_library` | feat(android): restyle Library screen with Material 3 cards and icons |
| `d58acd3` | 6: `library_empty`, `library_populated`, `add_invalid`, `add_resolved`, `smallest_portrait`, `large_font_library` | feat(android): redesign Add screen and pin Library runner-variant goldens |
| `080538d` | 2: `add_invalid`, `add_resolved` | test(android): pin runner-variant add_invalid and add_resolved goldens |
| `7d6ea97` | 5: `downloads_active`, `downloads_failure`, `player`, `settings_hub`, `large_font_settings` | feat(android): restyle Downloads, Player and Settings with Material 3 lists and cards |
| `bc3dda0` | 12: `library_empty`, `library_populated`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `settings_hub`, `smallest_portrait`, `large_font_library`, `large_font_settings` | fix(android): omit Add how-it-works guide when it would clip; prune stale goldens |
| `0d95fb7` | 4: `downloads_active`, `downloads_failure`, `player`, `settings_hub` | test(android): pin runner-variant Downloads, Player and Settings hub goldens |
| `a60e821` | 4: `library_empty`, `library_populated`, `smallest_portrait`, `large_font_library` | feat(android): rebuild Library as a Material 3 media list with Continue watching |
| `85630ff` | 4: `library_empty`, `library_populated`, `smallest_portrait`, `large_font_library` | test(android): pin runner-variant Library goldens |
| `2978524` | 6: `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player` | feat(android): rebuild Add, Downloads and Player as Material 3 screens |
| `6a0d080` | 6: `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player` | test(android): pin runner-variant Add, Downloads and Player goldens |
| `b58f6a3` | 17: `library_populated`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `settings_hub`, `smallest_portrait`, `large_font_library`, `large_font_settings`, `library_populated_dark`, `add_resolved_dark`, `downloads_active_dark`, `downloads_failure_dark`, `player_dark`, `settings_hub_dark` | feat(android): align screens with the design and add dark goldens |
| `58f2a2e` | 6: `library_empty`, `library_populated`, `smallest_portrait`, `large_font_library`, `large_font_settings`, `library_populated_dark` | test(android): pin goldens for the search placeholder and large-font nav labels |
| `278576a` | 15: `library_empty`, `library_populated`, `add_invalid`, `add_resolved`, `download_setup`, `downloads_active`, `downloads_failure`, `player`, `smallest_portrait`, `large_font_library`, `library_populated_dark`, `add_resolved_dark`, `downloads_active_dark`, `downloads_failure_dark`, `player_dark` | test(android): pin runner-variant goldens |
| `abc1078` | 4: `player`, `player_dark`, `player_fullscreen`, `player_fullscreen_hidden` | feat(android): landscape fullscreen playback |
| `693a1db` | 3: `player`, `player_dark`, `player_fullscreen` | test(android): pin runner-variant fullscreen goldens |
| `e5cfe63` | 1: `add_invalid` | feat(android): accept direct media links through the production source registry |
| `cbf3c56` | 1: `add_invalid` | test(android): pin the reviewed CI raster variant of the add_invalid golden |
| `7e7baa7` | 2: `downloads_failure`, `downloads_failure_dark` | fix(android): say why a download is waiting and stop promising an automatic resume |
| `cfa9adf` | 2: `downloads_failure`, `downloads_failure_dark` | test(android): pin the reviewed CI raster variants of the downloads_failure goldens |

## Drift investigation (FIX-20)

`docs/HANDOFF_2026-12-24_SESSION_END.md` ("Correction, 2026-12-25") already records the same 12 cases, the six recovered images, and about 40 local boots that did not reproduce the drift. This record adds the digests, the images and the runs below.

### Environment

Local runs, 2026-12-27, on the source and pins of `39035c9`. CI values are from the three run logs.

| Setting | Local | CI |
|---|---|---|
| Emulator | 37.2.13.0 (build 16740729) | 37.3.10.0 (build 16970787) |
| System image | `system-images;android-29;default;x86_64`, revision 8, `Android/sdk_phone_x86_64/generic_x86_64:10/QSR1.210820.001/7663313:userdebug/test-keys` | same package name; revision and fingerprint not logged |
| AVD | `ci29`, 320x640 | `avdmanager create avd -n test`, skin 320x640 |
| Cores | 4 (AVD), or 2 where `-cores 2` is listed | 2 |
| Host | AMD Ryzen 7 5825U, shared with other work | GitHub `ubuntu-24.04` image 20261129.29.1; CPU not logged |
| Density, font scale, locale | 160 dpi; `font_scale` unset (1.0); `ro.product.locale=en-US` | not logged |
| Animation scales | all 0 | set to 0 by the same preflight script |
| Guest renderer | `skiagl`; OpenGL ES 3.0 SwiftShader 4.0.0.1 | same |
| Host renderer, default flags | gfxstream; GLES `swangle`, Vulkan `lavapipe` (llvmpipe, LLVM 21.0.0) | not used |
| Host renderer, CI flags | gfxstream; GLES and Vulkan `swiftshader` (Subzero 1.3.0); RAM raised to 2048 MB | same |

Every boot used `-read-only -no-snapshot -no-window -no-audio -port 5576`. "CI flags" means `-gpu swiftshader_indirect -no-boot-anim -memory 1536`, from `.github/workflows/android-smoke.yml`. Before each run: `hide_error_dialogs=1`, `scripts/register_download_setup_golden_variant.py`, and removal of earlier exports. The class ran through `scripts/run_instrumentation_class.py`. CI instead uses `connectedDebugAndroidTest`.

### Five cold boots of the unchanged test

| Run | Added flags | Cores | Result |
|---|---|---|---|
| boot1, boot2, boot3 | none | 4 | 24 of 24 |
| ciflags | CI flags | 4 | 24 of 24 |
| ciflags-2core | CI flags, `-cores 2` | 2 | 24 of 24 |

All 24 PNG files were byte-identical across the five runs, and every raster digest equalled its pin:

| Case | Raster digest in all five runs | PNG file SHA-256 in all five runs |
|---|---|---|
| `library_empty` | `5b97acb6e5d74c5e4f115dc71bb5d7913689bdccd10de081e9e7275f1bb3560e` (equals the pin) | `d2e995edade5ecfdb5603a8115786e291e4526129bead633caa810211938aaee` |
| `library_populated` | `ccd3b8dfd8b681e6a0e63bf8d9fb4657f82d3c6a425483392afd00adb1d2fa84` (equals the pin) | `644881203502ce6dc3111e16c8324410cc16b88bffa89ab5dde6301ed7c0d30b` |
| `add_invalid` | `b991606f7b2f45b12145810766c8ea03ab5eb7140b76739f39d38a67bbcd43f7` (equals the pin) | `89698c884d586e08f251f4feed235ce7b4467cf08117088de0f37c4f4680a748` |
| `add_resolved` | `091ece8b33a196cc733c2d9b37f8f01bd4f12403866fc76318db730961eed629` (equals the pin) | `b59f64995a73b1acb4f58d2f075f098a7148010cab44e22f047c181d3ce7b948` |
| `download_setup` | `0bda1de4079901e4fa8c63c0195a7187d24423b8c5f41c3820c81a42a74d33c3` (equals the pin) | `06a44eda2ed9a6b0b09e90b53599aaef7d3c7af00441694fce09f91670da6660` |
| `downloads_active` | `47a72b1a4f632ac758310896e6ed69ecf9714e0b4563aebfcc93610a9326b9c4` (equals the pin) | `301a33318104b7afdd5f47325accaa112a9b3e5965408ca44395e4ddcec5f5de` |
| `downloads_failure` | `a3346bcb43e17a3e3b8d9466e895f2943933cedf1783d44cab5fe9224def4f5a` (equals the pin) | `78ed783a84b0c1a5ef8a7c5fbe8956ffb5ec7843e6d0dd3e33a0f5e3c802c9ba` |
| `player` | `a512e014ad474cbab4499d541de05346b1eaae8b753d3d5f46f22b593f5c7a83` (equals the pin) | `4a3a619d8ec88ce49eaf0bd1cac3041a4e752260aa53c93e962e01c2ecc303fe` |
| `settings_hub` | `a68cc7567ef4882bdd48cc33d33843bc3e1c0c809b0e87d7a5adb2bc1cdd276c` (equals the pin) | `b3b2c096214f7569a2d04b835539cc61b4655664cd2e5fdb3b11ba57bb2d6a56` |
| `smallest_portrait` | `3ed5f9fcbf0d71b9d6bbb9da2cad15f15ff660282ec3f48c7c6cf05346214308` (equals the pin) | `f592b3e92ad2e95e50d8b5bbea19f41598807af379bd8bd035690f2b5f4b9c6b` |
| `large_font_library` | `e7c9287fde8983b149af7ff7c62ef6ae776bbbe06319256013ba1fae9cf18d2c` (equals the pin) | `ef4797613dac7da476fbdc39fdfa834340cef5704fb0bb5f60053b04f8db61fe` |
| `large_font_settings` | `91bca90a1034e9b9fcf3812f4234f8358629212317c1c8b34c2e60daa58e51fd` (equals the pin) | `e73b5ddffbab731aed4acd50a6127a2b8175a2c40efe44b168cbdf59fb61987c` |
| `library_populated_dark` | `c4e590ce4e5b4a942ff0963e3d4dc8721918dfcb5baae4e45bc45710d7d48e9e` (equals the pin) | `2b7e5beacf13805eba1fdf8d724efa417917a824e3e022bc585e5e5558d25ed0` |
| `add_resolved_dark` | `b650a1297943b2895f32c6fb8871d7eeaa1f8379ac2ae5a85805068ba89df8aa` (equals the pin) | `eca3ba04e73c9428f5e1921081b58070d9083fc843b75af14a88140fdb31f09e` |
| `downloads_active_dark` | `4f24c478230a8d72b1c412600866795ca21ec021abbf73c64e54566e4c44d09e` (equals the pin) | `e47ea465ca42c25876ea289087e3fbc6a113a9b9af9e8c7132d0acbabc0f39e5` |
| `downloads_failure_dark` | `97c8c5d023ecc4b3b1ffecdec46d9fa640bd15651ab5995ea55a901a646ec7c2` (equals the pin) | `1d56495441a371e7a2066a5765268ce9865f7b8f12d47d5f7fa5b6645c17621c` |
| `player_dark` | `1f1aaee4138dfd8e9f6c2967bffcb490163fef8f6d2b70c92b7cb4e67c3f851f` (equals the pin) | `82450db7c3ca3e089c27a99e6fd609546bfc2d9cffd466fd0fe25aa8b75cfd2a` |
| `settings_hub_dark` | `f7566f0d3ab0d2c4ef786c201d3a0d1469127b78e654d7ed3fa45944ad716216` (equals the pin) | `ae5eb18659170a3c01d9ebaf20d91ca7f2e367321fa8cd1e380260b8d2672b30` |
| `player_fullscreen` | `4ca7362a4730e89f92c04b8874d75b186b38dd51d4af2d128695dd5a5445b6b4` (equals the pin) | `81bad52f682c01debc2db885c9a54243b497a08c44bf59ab333db56b60a96487` |
| `player_fullscreen_hidden` | `95690d70db37deb20d39b15cc3e4f284368603c738e6c1003d7b18f02c40a27f` (equals the pin) | `fbd9b5422d6c42f62bc77b6a8c2fe9be5602980d650207c6bff7c9a5aac95fa9` |
| `add_audio_summary` | `444f24ce313bc5748f7366801894c57dc21ca0fa206cbcc02dd3aee2c077e4d8` (equals the pin) | `c80b261133b17f9aaeaaf7be956742dca5869fb34a83211a576f4477ab8cb0aa` |
| `add_audio_languages_short` | `4e013d086f5a9092158e8d4773f5f2c1fa2b7c87220d7d730c2166baf74aa235` (equals the pin) | `9fcbe8a99f5092630344221ff309340854732268be234debee6df46ca13d895d` |
| `add_audio_languages_long` | `0276e76aaa7a6a23872cc926fd95ee0a8745eb4e0504805acb93e0370a4dcadf` (equals the pin) | `e7a2317865f3a784d08e94f8487326b0c3faba19863c425951d5d9e40ab7fe66` |
| `player_audio_languages` | `0bfddf62acd0930f44a28022ac520b893b56a0a619502b3d83afa20c15d3f49d` (equals the pin) | `baa266028211797e8e8f2fd31796df97d482fb3a0ffc153c49d8ed06575a7d4b` |

**What this shows:** on this host, these pins reproduce across cold boots, two host renderer stacks and two core counts. **What it does not show:** that CI's runners always produce them. The emulator build and host CPU differ from CI, the system image revision on CI is unknown, and the `096078c` drift did not occur here, so its cause is not identified and nothing done here fixes it.

### The `096078c` drift

Not reproduced, so there are no locally generated before and after images for it. The CI comparisons above are all there is. What the two logs show as equal: runner image, emulator build, emulator options, host renderer names and guest renderer. What they show as different: Azure region `westus3` on the passing run and AWS `us-west-2` on the failing one, and boot time (18,157 ms and 14,046 ms). A different host CPU changing SwiftShader's rounding would fit differences this small. It is a **hypothesis, not verified**: neither log records the CPU. The six recovered captures are 320x616 and contain no status bar or clock, so status bar content does not explain them.

### Fullscreen half-drawn capture (fixed by `99fd6ad`)

This is a separate, local drift, not one of CI's twelve. The `99fd6ad` commit message records that with one host CPU the `player_fullscreen` capture showed a half-drawn screen in 3 of 3 boots. The fix waits for the screen to be quiet (`uiAutomation.waitForIdle(1_000, 10_000)`) before the capture.

**Before, after and diff** are from the earlier investigation's local files in the main checkout (`tmp/golden-drift/fullscreen-before/`). They are unverified copies: no CI log prints their digests, and the exact source and command that produced them are not recorded with them.

| Image | Raster digest | File SHA-256 |
|---|---|---|
| before, boot 1 of 3 | `87ba49a1f0e887b26e2a5ff507adfb3392ba0f2beabd8bb086c40bedcea5bf6a` | `4bc837478378e7b36635febd0c8a58feb25e5dd6dd9e5644d9e386d9e8f070a1` |
| after (boot1 above, equals the pin) | `4ca7362a4730e89f92c04b8874d75b186b38dd51d4af2d128695dd5a5445b6b4` | `81bad52f682c01debc2db885c9a54243b497a08c44bf59ab333db56b60a96487` |

The before image is a blank screen with the status bar and its clock still drawn: the rotation and the hiding of the system bars had not finished. It differs from the pinned image in 204,797 of 204,800 pixels. The three before files have three different digests. Images: `tmp/next11/comparisons-fullscreen-earlier/` (`before.png`, `after.png`, `diff.png`).

**Re-running it did not reproduce the fault.** With the wait line temporarily removed (never committed) and the emulator confined to one host CPU (`taskset -c 0`):

| Condition | Without the wait | With the wait |
|---|---|---|
| `golden_player_fullscreen` alone, default flags | 3 of 3 equal the pin | 3 of 3 equal the pin |
| Whole class, CI flags, `-cores 2` | fullscreen cases equal the pin in 3 of 3 | fullscreen cases equal the pin in 3 of 3 |

So these runs neither confirm nor refute that the wait is what prevents the half-drawn capture.

### Capture timeout under one host CPU

In the whole-class runs confined to one host CPU, `golden_downloads_active_dark` failed in 3 of the 6 runs (two without the wait, one with it) with `ComposeTimeoutException: Condition still not satisfied after 2000 ms`, thrown from `captureToImage` while forcing a redraw. No image was captured, so this is a test timeout and not a changed rendering; every image those runs did export equalled its pin. Neither failing CI cases nor the normal local boots showed it. No change was made for it.

### Other leads from the earlier investigation (unverified)

Its `tmp/golden-drift/results.txt` (20-case pins of that time) reports 14 cases changing when SwiftShader's transcendental precision setting was set to 3 or 4, and no change across the guest CPU models and core counts that produced output, apart from the fullscreen case. I did not repeat these, and nothing ties them to CI's digests.

## Limits of this evidence

- The CI logs do not record the system image revision, screen density, locale, font scale or host CPU model.
- One failing run is the only CI record of the drift. Nobody has rerun `096078c`, so how often it happens is not measured.
- Six of the twelve CI images are unknown.
- The expected images are local renders tied to CI by raster digest only.
- Which image files the owner looked at when approving was not recorded with file digests before 2026-12-27.
- A passing run prints the digests of its captures but no images.
