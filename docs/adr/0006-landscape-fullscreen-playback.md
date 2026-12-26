# ADR 0006: Landscape fullscreen playback

**2026-12-26:** for the UI, `docs/UI_UX_SPEC_2026-12-23.md` is the reference, accepted by the owner; where this document and it disagree, it wins. Its decisions stay in force; its differences from the built app are open items there.

Status: accepted (amends ADR 0005)

## Context

ADR 0005 keeps the whole app in portrait and deliberately leaves out a fullscreen-landscape action for playback. A 16:9 video in a portrait window uses about a third of the screen, which is the main complaint about watching downloaded videos in the app.

## Decision

The Player gains a fullscreen mode that shows the video in landscape. Everything else in ADR 0005 stays as it is.

- **Scope.** Only the Player screen can enter fullscreen. Library, Downloads, Add, Settings and the Player's normal (non-fullscreen) layout stay portrait-only, with their fixed regions and bottom navigation unchanged.
- **Orientation.** The manifest keeps `MainActivity` locked to portrait. Entering fullscreen requests landscape at runtime (sensor landscape, so either landscape direction works). Leaving fullscreen requests portrait again. The app does not follow device rotation on its own: a person enters and leaves fullscreen with explicit controls.
- **Entering and leaving.** A Fullscreen button (48 dp, labelled for TalkBack) sits with the Player's controls. In fullscreen, an Exit fullscreen button and system Back both return to the portrait Player. Leaving the Player, or playback ending, also leaves fullscreen.
- **Fullscreen layout.** The video fills the screen, letterboxed to keep its aspect ratio, with the system bars hidden (immersive; a swipe from the edge shows them temporarily). A tap shows the controls over the video: Exit fullscreen, play/pause, -10s/+10s and the seek bar with position and duration. They hide again after a few seconds of no input, and stay visible while TalkBack is on or playback is paused. Speed and subtitle choices stay on the portrait Player.
- **Playback continuity.** Rotation must not interrupt playback. `MainActivity` handles orientation and screen-size configuration changes itself, so the Activity, the playback session and the Player's state survive entering and leaving fullscreen. Position, play/pause state, speed and subtitle choice carry across in both directions.
- **Resources.** The fullscreen layout is built in Compose from the current window size. No `layout-land` or `values-land` resources are added.

## Accessibility

Every fullscreen control meets the existing rules: at least 48 dp, labelled for TalkBack, and state not shown by colour alone. Controls never auto-hide while TalkBack is on. Fullscreen is never required: everything it offers remains available on the portrait Player.

## Testing

- Unit policy tests: the manifest stays portrait-locked; no landscape resource directories; `MainActivity` declares the configuration changes it handles.
- Instrumented tests: entering and leaving fullscreen keep position and play/pause state, Back leaves fullscreen before leaving the Player, controls show and hide on tap, hide on their own while playing and stay up while paused, and leaving the Player or reaching the end restores portrait.
- Goldens: a fullscreen Player with controls shown and with controls hidden at the compact landscape profile (640x320). Fullscreen draws the same in light and dark themes (black letterbox, white controls), so one theme is pinned.
- Controls staying up with TalkBack on is covered by a unit test of the auto-hide policy; the instrumented tests cover the paused case.

## Consequences

- ADR 0005's "Playback remains portrait; a fullscreen-landscape affordance is intentionally absent" is replaced by this ADR. Its other rules still apply.
- `docs/PORTRAIT_UI_POLICY.md` gets an exception for Player fullscreen, pointing here.
- Landscape support anywhere other than Player fullscreen is still a regression unless a later ADR says otherwise.
