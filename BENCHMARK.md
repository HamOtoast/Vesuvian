# Benchmark: Vesuvian vs Sodium

2026-11-30. RX 6600 (driver 32.0.21045.29003), Ryzen 5 4500, Windows 11, Java 25, Minecraft 1.21.11, 1600x900 windowed,
render distance 12, vsync off, unlimited FPS, texture filtering NONE, fancy clouds. Sodium 0.8.15-beta.1 (its other
settings at defaults). Both run in the Fabric dev environment with the same harness (`bench/`), seed 8675309, and a
fresh copy of the same saved world for every run. Validation off. Two rounds, order swapped. Values are round 1 / round 2.

| Scene | Vesuvian avg FPS | Sodium avg FPS | Vesuvian 1% low | Sodium 1% low |
|---|---|---|---|---|
| 501 mobs + 225 chests | **416 / 403** | 218 / 213 | **165 / 161** | 114 / 107 |
| Seed flight, 24 blocks/s, 25 s | 1310 / 1287 | 1308 / 1238 | 359 / 326 | 354 / 312 |
| Rotating 30 deg/s | 1314 / 1302 | 1338 / 1287 | 567 / 528 | **650 / 564** |
| Standing still | 1318 / 1315 | 1327 / 1302 | 518 / 498 | **607 / 548** |

Average of both rounds: mobs +90% for Vesuvian; flight +2%, rotating 0%, standing 0%, all within run-to-run spread (ties).
Sodium's 1% lows are about 11-12% better rotating and standing; Vesuvian's are 47% better with mobs.
The mob result includes "limit distant mobs": mobs over 12 blocks away refresh at 120/60/30 Hz by distance (Sodium updates
every frame). Before that feature it was 345 vs 218.

## A/B tests (RD 12, standing)
- HUD cache: no gain in survival, about -50 FPS in spectator, +5% with F3 open (1164 -> 1227). Enabled only with F3 open.
- Animate only visible textures: no measurable difference. Left on.

## Not measured
- Render distance 32 and 64 (32 is the vanilla maximum), chunk load speed, the circular flight, NVIDIA, Intel, fullscreen, Java 21.
- Vanilla OpenGL.

## Known differences between the runs
- Vesuvian drew its small FPS counter; Sodium did not.

## Older results kept in bench-results/invalid (some valid but superseded)
- round0: RD 32 measured before chunks had loaded.
- round1: Sodium and Vesuvian used different texture filtering; also one of the runs overlapped another game.
- round2: Minecraft's 30 FPS idle cap (60 s without input) hit flight and mob scenes; worlds had different numbers of stray mobs.
  The same cap probably produced the early "1% low of 31" for Vesuvian's flight.

Earlier valid round (before the last batch) is in invalid/round3-valid-before-batch2.jsonl: mobs 338, standing 1012, rotating 961, flight 922.

## Vesuvian GPU time, standing still (us, profiler on)
Opaque terrain ~342, rest (GUI and late passes) ~89, translucent ~64, sky ~30, present blit ~26, clouds ~21. Total ~590.
The ~250 us that earlier runs could not explain was (1) fences tagged one frame late and (2) the render thread waiting for the
present thread to acquire an image.
