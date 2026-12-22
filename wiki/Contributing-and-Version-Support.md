# Contributing & Version Support

Eidos keeps plugin code independent of Minecraft's internal server changes by splitting the codebase into a clean API core and small per-version adapters.

---

## How the Repository Is Organized

| Module | Purpose |
|---|---|
| `core/` | Public API (`me.stella.eidos.api`), task lanes, spatial index, packet frames, virtual entity logic, sound/particle dispatchers, and the experimental [synthesized SFX](Synthesized-SFX) compiler and player. Zero server-internal dependencies. |
| `nms/common/` | Shared packet sequencing and adapter contracts (`ComposedPlatformBridge`). Compiles without any server jar. |
| `nms/v1_21_4/` | Thin adapter for Mojang-mapped Paper/Leaf `1.21.4`. |
| `nms/v1_21_11/` | Thin adapter for Mojang-mapped Paper/Leaf `1.21.11+`. |
| `cook-nms/` | Helper tool that extracts Mojang-mapped server jars and test runtime libraries from Paperclip/Leaper bundles. |
| `cook-sfx/` | Build-time tool that turns Mojang's sound assets into the compact vanilla sound dictionary (`.esdx`) used by synthesized SFX. Not included in the plugin jar. |
| `global/` | Packages the final shaded plugin at `global/target/Eidos.jar`. |

---

## Building from Source

### Prerequisites
* JDK 21 or newer
* Maven 3.9 or newer
* Mojang-mapped server jars for `1.21.4` and `1.21.11` in `libs/nms/` (see [libs/nms/README.md](https://github.com/LUCKYVN-NETWORK/Eidos/blob/main/libs/nms/README.md) in the repository)

### Build & Run All Tests
```bash
mvn -B -Dcook.skip=true clean test package
```

* Output plugin jar: `global/target/Eidos.jar`
* Drop `-Dcook.skip=true` if you want `cook-nms` to extract server jars from `libs/dist-server/` first (add `-Dcook.testlibs=true` to unpack per-version server test libraries into `libs/nms/test-libs-1.21.4/` and `libs/nms/test-libs-1.21.11/`).
* Pass `-Deidos.nms.1_21_4=...` or `-Deidos.nms.1_21_11=...` if your server jars live outside `libs/nms/`.

---

## Test Coverage & Multi-Version Verification

* **Offline reactor suite (`533` tests):** `core` (`450`), `cook-sfx` (`5`), `nms/common` (`22`), `nms/v1_21_4` (`28` real-packet and ordering tests), and `nms/v1_21_11` (`28` real-packet and ordering tests), plus repeatability stress/race passes (`ScopeRaceStressTest`, `RenderRaceTest`, `RenderBudgetStressTest`, `FrameFlushDispatchBenchmarkTest`).
* **Live server & bot verification:** Verified on both **Paper `1.21.4`** and **Leaf `1.21.11`** with automated headless bots — covering version adapter startup, PlugMan reload & reload-guard protection, live consumer contract & wire packets (all 5 virtual entity types, `PacketFrame` + particles + sounds, `LaneFlow`, `PlayerLocator`), 20-bot / 200-entity orbit/teleport/metadata load, and zero-leak disconnect checks.

---

## Deeper Documentation in the Repository

If you are working on Eidos itself or adding support for a new Minecraft version, read these repository documents next:
* [AGENTS.md](https://github.com/LUCKYVN-NETWORK/Eidos/blob/main/AGENTS.md) — engineering rules, package layout checks, commit format, and performance budgets.
* [docs/NMS_LAYERING.md](https://github.com/LUCKYVN-NETWORK/Eidos/blob/main/docs/NMS_LAYERING.md) — walkthrough for adding a new version adapter module.
* [docs/ARCHITECTURE.md](https://github.com/LUCKYVN-NETWORK/Eidos/blob/main/docs/ARCHITECTURE.md) — internal design notes and concurrency details.
