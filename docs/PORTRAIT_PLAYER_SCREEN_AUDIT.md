# Portrait Player Screen Audit

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins.

## Scope

This note covers OYP-902: the portrait-only player screen structure and deterministic layout policy.

It does not claim OYP-903 lifecycle persistence, OYP-904 MediaSession integration, OYP-905 device playback E2E, or OYP-1900 full offline acceptance.

## Implementation

`PlayerScreen` defines a portrait player surface with:

- a fixed full-width 16:9 video region;
- bounded title and timeline text regions;
- visible skip-back, play/pause, and skip-forward transport controls;
- visible speed, subtitles, and audio secondary controls;
- no rotate/fullscreen-landscape action; and
- no scroll container around primary playback controls.

The screen uses the Midnight Transit spacing and minimum-touch-target tokens from the existing Android shell/theme layer.

## Qualification

The former `PlayerScreen`/`PlayerScreenLayoutPolicy` (and its unit test) were removed as dead code; the live screen is `PortraitPlayerScreen` in `ui/PlaybackScreen.kt`. Its portrait/no-scroll contract is covered by `ProductionComposeLayoutAccessibilityTest` and the golden tests.

Exact-head CI must pass before this milestone is reconciled in the canonical TODO.
