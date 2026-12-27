# ADR 0005: Portrait-only fixed-region Android UI

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins. Its decisions stay in force.

Status: accepted for v1; amended by [ADR 0006](0006-landscape-fullscreen-playback.md) (landscape fullscreen playback), and on 2026-12-24 for large text and on 2026-12-27 for removal reviews (both below)

## Decision

Offline YT Player supports Android portrait orientation only for v1. The main Activity is locked to portrait and no landscape-specific resource or alternate navigation model is maintained.

Primary screens use fixed regions: a fixed top application/control region, a bounded content region, fixed primary actions when present, and the fixed four-destination bottom navigation (`Library`, `Downloads`, `Add`, `Settings`). Primary actions must be discoverable and reachable without scrolling. Only naturally unbounded collections or long detail content may scroll.

If a set of controls cannot fit the supported compact portrait profile, it must be split into a focused subpage/tab rather than placed below the fold. There is no horizontal control carousel, navigation drawer, rotate action, or gesture-only important action. The Player's fullscreen mode (ADR 0006) is the only landscape surface.

## Accessibility and insets

Interactive targets are at least 48 dp. System safe-drawing insets are applied by the scaffold. Text scaling is part of compact-profile qualification; large text must not make primary actions inaccessible. Controls require semantic/TalkBack labels and state may not be communicated by color alone.

## Large text (amendment, 2026-12-24)

At the default text size every control fits without scrolling, as decided above. Large text is the exception, approved by the owner:

- **Above 1.3x text**, a screen may have one scrolling body: everything between its title and its fixed actions scrolls. The title, the primary action and the bottom navigation stay fixed. The owner approved this on 2026-12-23 with the 2.0x layouts in `docs/UI_UX_SPEC_2026-12-23.md`.
- **At 1.3x text on the smallest supported screen (320 by 640 dp)**, the Settings list and the Settings pages Downloads, Storage and About may scroll their body in the same way. Their fixed actions stay fixed: Storage's two cleanup buttons and About's Diagnostics row. The owner approved this on 2026-12-24, in place of tightening those pages.
- No other screen may need scrolling to reach a control at 1.3x or below.
- Scrolling is vertical only, and a primary action is never inside the scrolling body.

## Removal reviews (amendment, 2026-12-27)

Approved by the owner. When a removal of audio languages or subtitles is being confirmed, the review of what goes and what stays may scroll at any text size, because the list has no fixed length and must not be cut off. The question, Cancel and Confirm stay fixed outside the scrolling list. Scrolling is vertical only.

`SettingsLargeTextReachInstrumentedTest` checks that every last control on those pages can be reached and used at 1.3x on a 320 by 640 dp screen.

## Rationale

A single orientation reduces layout permutations and makes the product's fixed-control rule testable. It also matches the intended phone-first offline listening/viewing workflow while avoiding hidden controls that require exploratory scrolling.

## Consequences

- New screens must use/reuse fixed-region layout primitives.
- UI tests/goldens target compact and large portrait profiles, including text scaling.
- Landscape resources/features are a regression unless this ADR is explicitly superseded.
- Playback remains portrait outside fullscreen. ADR 0006 adds the one exception: an explicit Player fullscreen mode that shows the video in landscape.
