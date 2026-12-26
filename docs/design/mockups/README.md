# Material 3 redesign mockups

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins.

Static HTML mockups of the four main screens, each in dark and light theme, at a 390×844dp
phone viewport. They were the reference for the Material 3 rebuild of Library, Add,
Downloads and Player (December 2026). The PNG beside each page is its rendering.

| Screen | Dark | Light |
|---|---|---|
| Library | [library-dark.html](library-dark.html) | [library-light.html](library-light.html) |
| Add | [add-dark.html](add-dark.html) | [add-light.html](add-light.html) |
| Downloads | [downloads-dark.html](downloads-dark.html) | [downloads-light.html](downloads-light.html) |
| Player | [player-dark.html](player-dark.html) | [player-light.html](player-light.html) |

The bottom navigation links between pages of the same theme. The pages load Manrope from
Google Fonts and otherwise have no dependencies.

To render one the way the PNGs were made:

```sh
chromium --headless=new --hide-scrollbars --force-device-scale-factor=1 \
  --window-size=390,844 --virtual-time-budget=4000 \
  --screenshot=library-dark.png "file://$PWD/library-dark.html"
```

These are design references, not specs. The app keeps these differences on purpose:

- The Player has no overflow (⋮) menu.
- The Player's Audio control is disabled when the video has a single audio track.
- On narrow phones the Add quality buttons drop the check mark so four labels fit.

The pinned screenshots in `ProductionComposeGoldenTest` are the source of truth for how the
app looks.
