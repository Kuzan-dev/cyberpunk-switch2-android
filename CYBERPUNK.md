# Cyberpunk 2077 (Switch 2) on Android: work in progress

This branch is Banana Native (MIT, see `LICENSE`) with the work done to run the **Switch 2 release of Cyberpunk 2077: Ultimate Edition**
(title `0400DDB020648000`, v393216) natively on Android phones with Adreno GPUs. It is shared so that others can continue it.

No game files are included. You need your own dump of the game.

## State

Tested on a OnePlus 15 (Adreno 840):

- it boots, reaches the title screen, the menus and the world; the game can be played;
- Mesa Turnip is the recommended driver (the profile's `recommend` row); Qualcomm's driver still hangs with image buffers;
- frame rate is low (it was around 10-16 fps with Turnip in November 2026, before the later CPU / GPU work in the `cp77:` commits);
- open problems: lighting that is too weak in some scenes (haze at midday), occasional broken geometry.

## What was changed

The commits on top of upstream `af1ed596` (`git log af1ed596..`):

- `6e6d9ae2` the base work: the game profile (`dm/games/0400DDB020648000/`), the green screen fix (push banks c[24..31] in `vka_bind.c`),
  the per-ID tables for storage images (set 3) and image buffers (set 4, with an R32_SFLOAT twin), the translator fix for the gather bias
  (`TexturePass.cs`), the guest thread TLS pointer at TLR+0x1f0 (`dm/host/thread.c`), debug commands (`poke`, `vpeek`);
- the `cp77:` commits: global illumination fixes, BRDF LUT, froxel fix, CPU and GPU optimizations, barrier dedup, FSR 3.1 as the DLSS stand-in,
  native DLSS scale, LOD bias and anisotropy caps, and `scripts/cp77_bench.py` (an automated benchmark over adb).

The commit messages and `docs/env_switches.tsv` describe the switches (`DM_VK_*`, `DM_NVN_*`) added along the way.

## Building

As upstream (`android/`, `dm/games/README.md`), with the game key `0400DDB020648000`, for example:

    cd android/app
    ./gradlew -PnxApp=cp77 -PnxGames=0400DDB020648000 assembleDebug

Gradle 8.14 does not run on Java 25: use a JDK 17 or 21 (`JAVA_HOME`).
