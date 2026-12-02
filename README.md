# Cyberpunk 2077 (Switch 2) on Android: work in progress

An experiment to run the **Switch 2 release of Cyberpunk 2077: Ultimate Edition** (title `0400DDB020648000`, version 393216)
natively on Android phones with Adreno GPUs. It is shared unfinished so that others can continue it.

> [!NOTE]
> Unofficial and experimental. Not affiliated with CD PROJEKT RED, Nintendo, or the projects this code comes from.
> No game files, firmware or keys are included, and none will be: you need a dump of a game you own, made from your own console.

## Where the code comes from

This repository is a fork of **Banana Native** (an Android port of [nxnative](https://github.com/seedds/nxnative) by seedds),
under its MIT license (`LICENSE`, kept as it is with its copyright notices). Everything in it except the Cyberpunk work below
is theirs; see `docs/` for how the runtime works. Third-party code (Ryujinx's shader translator in `dm/third_party/ryujinx`, and others)
keeps its own license.

## State

Tested on one phone, a OnePlus 15 (Adreno 840):

- it boots, reaches the title screen, the menus and the world; the game can be played;
- Mesa Turnip is the recommended driver (the profile's `recommend` row); Qualcomm's driver still hangs with image buffers;
- the frame rate is low (around 10-16 fps with Turnip in November 2026, before the later CPU and GPU work in the `cp77:` commits);
- open problems: lighting too weak in some scenes (haze at midday), occasional broken geometry.

## What was changed

The commits on top of upstream `af1ed596` (`git log af1ed596..`):

- `6e6d9ae2`, the base work: the game profile (`dm/games/0400DDB020648000/`), the green screen fix (push banks c[24..31] in
  `dm/gfx/vk_android/vka_bind.c`), per-ID tables for storage images (set 3) and image buffers (set 4, with an R32_SFLOAT twin),
  a translator fix for the gather bias (`TexturePass.cs`), the guest thread TLS pointer at TLR+0x1f0 (`dm/host/thread.c`),
  debug commands (`poke`, `vpeek`);
- the `cp77:` commits: global illumination fixes, BRDF LUT, froxel fix, CPU and GPU optimizations, barrier dedup, FSR 3.1 as
  the DLSS stand-in, native DLSS scale, LOD bias and anisotropy caps, and `scripts/cp77_bench.py` (an automated benchmark over adb).

The commit messages and `docs/env_switches.tsv` describe the switches (`DM_VK_*`, `DM_NVN_*`) added along the way.

## Building

As in upstream (`android/`, `dm/games/README.md`), with the game key `0400DDB020648000`:

    cd android/app
    ./gradlew -PnxApp=cp77 -PnxGames=0400DDB020648000 assembleDebug

Gradle 8.14 does not run on Java 25: use a JDK 17 or 21 (`JAVA_HOME`).

## License

MIT, as upstream: see `LICENSE`.
