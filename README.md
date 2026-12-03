# Vesuvian
Vesuvian is a Vulkan based Minecraft renderer. It comes with built-in shader support, and offers superior entity rendering. Disclaimer, I did use AI to help me code,

**[Download](https://github.com/HamOtoast/Vesuvian/releases)** | **[Discord](https://discord.gg/txfvwTCgMx)** | **[Report a bug](https://github.com/HamOtoast/Vesuvian/issues)**

> **Status: alpha.** Tested on one PC so far (Windows 11, AMD Radeon RX 6600). Bug reports from other GPUs, drivers and
> operating systems are very welcome.

## Features
- Full Vulkan 1.3 renderer for Minecraft 1.21.11 (Fabric). Without a shader pack the picture matches vanilla.
- Runs OptiFine/Iris-format shader packs (tested: BSL, Complementary Reimagined and Unbound, Bliss, Sildur's Vibrant).
- GPU-driven terrain culling and fast entity rendering: hundreds of mobs and chests stay smooth.
- **Tune by measuring** (Settings > Presets): times each speed setting on your PC and keeps the fastest.
- If Vulkan can't start, the game falls back to normal OpenGL instead of crashing.

## Requirements
- Minecraft 1.21.11, Fabric Loader 0.16+, Fabric API, Java 21+
- A GPU and driver with Vulkan 1.3
- Not compatible with Sodium or Iris (the game will refuse to start with them installed). Other mods that draw with
  OpenGL directly will probably not work.

## Editions
| Jar | For |
|---|---|
| `vesuvian-<version>.jar` | Normal play |
| `vesuvian-<version>-debug.jar` | Testing: adds a **Debug** tab with an in-game benchmark, a system report (OS, CPU, RAM, GPU, driver, settings, mods), shader buffer dumps and a profiler. Reports are saved in `.minecraft/vesuvian-reports`. |

When reporting a bug (on [GitHub](https://github.com/HamOtoast/Vesuvian/issues) or the [Discord](https://discord.gg/txfvwTCgMx)), please attach a system
report or benchmark file from the debug edition and `logs/latest.log`.

## Building
Needs JDK 21 or newer and the [Vulkan SDK](https://vulkan.lunarg.com/) (for `glslc`).

```
./gradlew build                    # release jar in build/libs
./gradlew build -Pedition=debug    # debug edition
```

## Development notes
- Clean room: no code from Sodium, Iris, VulkanMod or OptiFine was read, copied or translated.
- `bench/` holds the benchmark harness used for comparisons (see [BENCHMARK.md](BENCHMARK.md)). Shader packs and other
  mods used for comparison are not included in this repository.

## License
Vesuvian's own code: all rights reserved for now. Bundled libraries keep their own licenses; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
