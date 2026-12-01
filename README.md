# Combat Data

Client-side Fabric mod for Minecraft 1.21.11 that keeps a rolling recording of sword PvP fights and shows
statistics and charts in game. It only observes: nothing is sent over the network.

## Features

- Rolling buffer (1–120 min) with a REC indicator on the HUD; F9 saves the buffer, and fights can be saved
  automatically when they end (off by default).
- Hit tracking: confirmed hits, misses with their cause, reach, aim offset, crits and sweeps.
- Aim coaching: where every swing was on the body (misses too), which side misses go, tracking against
  strafing and jumping opponents, flicks, aim in the air and by distance, with concrete tips on what to change.
- Jump reset, W-tap, combos, trades and 3 block hit analysis.
- Charts, per-fight breakdown, top-down fight replay and progress across recordings.
- Game modes: the kit (sword, axe & shield, mace, crystal, pot, UHC, SMP, bow) is recognised from your inventory and
  the fight, with a confidence. Pearls, potions, golden apples, totem pops, crystals, anchors, shield disables, mace
  smashes, arrows and deaths are recorded for you and your opponent; rounds are split at deaths.
- Evidence on every mode value: observed (green), calculated (blue) or estimated (yellow), with a confidence
  percentage ("full confidence" from 90%).
- 3D replay: the fight with real player models (skins, armor, held items, shield and swing animations) over the
  recorded blocks, in your resource pack. Cameras: first person, behind a player, free (WASD/E/Q) and overview;
  hitboxes, aim rays, hit rays, health bars, timeline with hits, actions and rounds, 0.1x–4x. Recorded per tick
  during fights: every player's pose, gear when it changes, the blocks around the fight and their changes
  (about 0.8 MB per 20 minutes of fighting). Open it from View with "3D replay ▶".
- Replay analysis: a side panel with the current round (hits/swings, accuracy, hits taken, best combo, crits, mean
  reach, totems/pearls/pots) and every event; click or ↑/↓ jumps half a second before it and shows its details
  (reach, aim offset, type, charge, ping, knockback, evidence). In the scene: hit markers with reach, spacing line
  with distance, movement trails, running combo, water and lava, the held item in first person. Camera paths like a
  video editor: K adds a keyframe, P plays the smooth path, Backspace removes the last key.
- Hit zones: where each hit landed on the opponent's hitbox (head, body, legs; left, center, right) on the markers,
  in the event details and as a figure with shares per round.
- Inventory (I): your whole inventory at every moment of the fight like the game shows it (hotbar with the slot in
  hand, armor, offhand, counts, durability) and what was used this round. Opponents' inventories are not sent to
  the client; for them only hands and armor are shown.
- Overlay menu (U or "Overlay ⚙"): switch every element of the replay overlay on or off (analysis panel and its
  parts, players, held items, inventory, combo, name tags, hitboxes, look, hit lines, markers, labels, spacing,
  trails, held item, key help); remembered for the next replay. Presets: all on, minimal, default.
- Arrange mode (L or "Arrange…" in the overlay menu): drag the player list, inventory, combo counter and moment box
  anywhere, resize them by the corner or the mouse wheel, put the analysis panel left or right and make it wider or
  narrower. The layout is saved relative to the window size; "Reset" restores the default.
- Replay: actions as tags over the players and marks on the timeline, a "this moment" panel with the evidence of each
  event, 0.1x–4x speed and keys (space, ←/→ 5 s, , . one tick, [ ] speed, N/M round).
- Optional HUD indicators, each movable and resizable: exact health, reach of the last hit, combo, ping,
  attack charge, jump reset timing and 3 block hits (with note block sounds), session totals. They show only
  your own data about what already happened.
- Fight summary card on the HUD, themes, Russian and English interface, search across the menu (Ctrl+F).
- Works with VulkanMod: everything is drawn with standard GUI fills and text.

## Controls

| Key | Action |
|---|---|
| Right Shift | Open the menu |
| F9 | Save the buffer |
| unbound | Add a marker, reset the buffer, show or hide indicators |

Commands: `/combatdata open`, `/combatdata save`, `/combatdata marker`, `/combatdata reset confirm`.

## Building

Requires JDK 21.

```
./gradlew build      # builds the mod and runs core tests
./gradlew runClient  # starts the game with the mod
```

The jar is written to `build/libs/`. Recordings are stored in `.minecraft/combatdata/recordings/`, settings in
`config/combatdata.json`.

## License

MIT, see [LICENSE](LICENSE).
