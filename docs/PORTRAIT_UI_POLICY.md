# Portrait-only UI policy

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins.

Offline YT Player supports Android portrait windows only for v1.

- `MainActivity` is locked to `portrait` in the manifest. It handles orientation and screen-size changes itself so Player fullscreen can rotate without rebuilding the Activity.
- Exception: Player fullscreen shows the video in landscape while it is on ([ADR 0006](adr/0006-landscape-fullscreen-playback.md)). It is entered and left only by explicit controls, and is built in Compose without landscape resources.
- No `layout-land`, `values-land`, landscape navigation, rotate-to-landscape, or landscape-only feature may be introduced, other than Player fullscreen.
- Primary screens use a fixed top region and fixed bottom navigation. Primary actions remain in a fixed action region when present.
- Only naturally unbounded content such as library/download lists may scroll. The exceptions are large text and removal reviews; see the 2026-12-24 and 2026-12-27 amendments in ADR 0005.
- If controls cannot fit on a supported portrait profile, move secondary controls to a focused subpage rather than requiring discovery scrolling.
- System safe-drawing insets are applied by the shared scaffold.
- The compact qualification baseline is 640 dp portrait height. Large-font policy checks use at least 1.30x font scale; later device/UI tests must add stronger accessibility-scale coverage.

The app's primary destinations are Library, Downloads, Add, and Settings, with Library as the launch destination. No navigation drawer, horizontally scrolling navigation, or gesture-only primary action is permitted.
