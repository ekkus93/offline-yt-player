# Playback Position Audit

## Scope

OYP-903 defines durable playback-position semantics independently of the Android lifecycle wiring.

## Policy

- Periodic persistence is bounded to a five-second default interval rather than writing on every player tick.
- Lifecycle transitions use the same durable `LibraryStore::save_playback_position` path and can force a final write independent of the periodic cadence.
- Saved positions resume directly when they are meaningfully before the end of the item.
- A video is finished when no more than a tenth of its length is left, never less than 1 s or more than 30 s (changed 2026-12-26, commit `94219c8`; before, the final ten seconds). The start is never finished, nor is anything of unknown or zero length. A finished video is stored, and read, as position 0.
- Positions beyond a known duration are clamped safely.

## Qualification

`playback_position` unit tests prove bounded periodic cadence, intelligent resume behavior, and durable round-trip persistence including the near-end completion threshold. Android lifecycle/player callbacks can consume this policy without duplicating persistence semantics.
