# AGENTS.md — Eidos Engineering Standards & Performance Guide

This document governs contributors, LuckyVN plugin integrators, and AI coding agents working in **Eidos** (`me.stella.eidos`).

---

## 1. Internal Wording & Public Hygiene

Internal planning and tracking vocabulary must never leak into public surfaces.

- **Forbidden in public surfaces** (`README.md`, public Javadocs, class/method/config names, runtime logs, Git commit subjects/bodies, PR titles):
  - `phase`, `tier`, `stage`, `sprint`, `milestone`, `epic`, `roadmap`, `step 1/2`, `audit`, `preliminary`, `WIP`, `TODO-phase`, `D1/D2/D3`.
- **Where internal notes belong:** Keep internal architectural trade-offs, design rationale, and deferred data-layer notes strictly inside `docs/` (e.g., [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)).
- **Runtime logs & Javadocs:** Describe concrete behavior, contracts, and constraints — never implementation chronology.

---

## 2. Commit Message Standards (Conventional Commits)

Every change must use atomic Conventional Commits: one logical change per commit.

### Format
```text
<type>(<scope>): <imperative summary>
```
- **Subject line:** lowercase, imperative present tense (`add`, `fix`, `reduce`, `enforce`), no trailing period, `<= 72` characters.
- **Allowed `<type>`:**
  - `feat` — new capability or public API
  - `fix` — bug fix or race/leak resolution
  - `perf` — measurable performance, allocation, or packet-budget improvement
  - `refactor` — internal restructuring without behavior change
  - `test` — unit, integration, benchmark, or stress tests
  - `docs` — documentation updates (`README.md`, `AGENTS.md`, `docs/`)
  - `build` — Maven POMs, `cook-nms`, shading, enforcer rules
  - `chore` / `ci` — maintenance or CI configuration
- **Allowed `<scope>`:**
  `execution`, `platform`, `runtime`, `effects`, `data`, `api`, `nms`, `nms-common`, `nms-2104`, `nms-2111`, `cook-nms`, `global`, `bench`, `deps`.
- **Body (when non-trivial):** Explain *why* the change is needed and include before/after metrics for `perf` commits. Never include internal phase/tier labels or AI attribution.

### Examples
- **Good:**
  - `perf(platform): bucket PlayerSpatialIndex by 16x16 chunks`
  - `fix(nms-common): release ByteBuf in createPassengersPacket`
  - `test(bench): add 10k-task SerialPipeline FIFO stress suite`
- **Bad:**
  - `feat(phase-2): implement tier 1 roadmap step 3`
  - `update files.`
  - `WIP fix stuff`

---

## 3. Package Structure Rules (Avoid Flat Packages)

Do **not** place `.java` files directly inside flat parent packages (`me.stella.eidos.execution`, `me.stella.eidos.platform`, `me.stella.eidos.runtime`, `me.stella.eidos.effects`, `me.stella.eidos.data`, or `me.stella.eidos.nms.common`). Organize every class under its domain sub-package:

- `me.stella.Eidos` — plugin bootstrap (`global/` only)
- `me.stella.eidos.api` — public service entrypoints (`EidosService`, `EidosRuntime`, `EidosConfig`)
- `me.stella.eidos.execution.{contract,engine,flow,primitive}` — execution modes, 3-lane engine, `LaneFlow` lane chains, `AtomicSlot`, `SerialPipeline`
- `me.stella.eidos.platform.{bridge,network,spatial,lifecycle}` — version bridges, traffic shaper & packet frames, spatial index, Bukkit lifecycle
- `me.stella.eidos.runtime.{entity,model,tracking}` — virtual entity types, immutable state/transform models, entity manager & move tracking
- `me.stella.eidos.effects.{contract,sound,particle,hud}` — effect contracts, sound/particle dispatchers, HUD patch DTOs
- `me.stella.eidos.data.{contract,registry}` — component keys, providers, thread policies, registry
- `me.stella.eidos.nms.common.{contract,compose,bridge}` — version-neutral packet facets, packet sequencing, and `ComposedPlatformBridge` (no server internals; see [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md))
- `me.stella.eidos.nms.{v1_21_4,v1_21_11}` — thin per-version adapters

`PackageStructureRuleTest` enforces this rule in CI.

---

## 4. Architecture & Concurrency Guardrails

1. **Zero Main-Thread Blocking:**
   - Never construct NMS packets, run spatial distance filtering, or perform disk/network I/O on the Bukkit main thread.
   - Use `EidosExecutor` (`ExecutionMode.SYNC`, `ASYNC`, `VIRTUAL`) with explicit hops: `switchLane(...)` for a single hop, a prebuilt `LaneFlow` started via `executor.start(...)` (or `executor.fire(...)` when nobody waits on the result) for multi-lane chains. Never wait on one lane for another; use `thenCompose` instead.
   - Never call `.join()` or `.get()` on a `SYNC` future from an `ASYNC` pool thread (pool starvation / shutdown deadlock risk), and never block on `ParticleDispatcher` futures inside an open `PacketFrame`.
   - Call `EidosRuntime.close()` (or `shutdown()`: it marks the executor shutting down, then closes the engine) in `onDisable`: Bukkit cancels a plugin's tasks at disable, so queued main-thread hops and pending `SYNC` statuses settle with `RejectedExecutionException` only through it. A status failed that way means the task never ran.
2. **Strict `core` ↔ `nms` Boundary:**
   - `core` (`eidos-core`) must have zero compile-time NMS or ProtocolLib dependencies; all NMS packets and connection handles remain opaque `Object`s behind `PlatformBridge`.
   - `nms/common` names no `net.minecraft`, `com.mojang`, CraftBukkit or Netty types and compiles without a server jar. Packet order and diffing live in its `compose` layer; each version module (`v1_21_4`, `v1_21_11`) implements the `contract` facets against its own server jar and extends `ComposedPlatformBridge`.
   - Never shade `net.minecraft.*`, `org.bukkit.*`, `io.netty.*`, or `com.comphenix.*` into `global/target/Eidos.jar`. Keep `paperweight-mappings-namespace: mojang` in `MANIFEST.MF`.
3. **Resource & Lifecycle Hygiene:**
   - Track viewers strictly by `UUID` (never store `Player` references in long-lived sets/maps).
   - Every viewer-indexed state (`VirtualEntityManager`, `PacketSoundDispatcher`, `PacketFrameCoordinator`, `ClientProtocolGate`, `PlayerSpatialIndex`) must clean up on `PlayerQuitEvent` via `BukkitLifecycleBridge`.
   - Release manually allocated Netty buffers in `try/finally { buf.release(); }` and bound all NMS static caches.
   - Consumer-owned Eidos resources (tasks, virtual entities, components) go through `EidosService.scope(plugin)`, and other Eidos teardown is released in `scope.onClose(...)` hooks, not in `onDisable`: the scope closes before `onDisable` while the plugin's classes still load.
   - Reload plugins built on Eidos only with `/plugman reload <Plugin>`; never `disable`/`enable` or `restart` them (Paper cannot re-enable a plugin from its closed jar), and never reload Eidos while dependents are enabled (`reload-guard.enabled`).
4. **Offline Unit Test Caveats (Paper 1.21+):**
   - Calling `org.bukkit.Sound` constants or `new ItemStack(Material.*)` without a booted Paper server throws `IllegalStateException: No RegistryAccess implementation found`. Use `SoundRequest.ofKey(...)` and test-stubbed `ItemStack`s in offline JVM tests.

---

## 5. Base Performance Standards

All contributors must maintain these baseline budgets and verify them before merging:

### A. Packet & Netty Budget
- **Framed Tick Flush Cap:** Any framed multi-system tick (`try (PacketFrame f = eidos.openPacketFrame())`) must emit **`<= 1` connection send per viewer per frame** (or `<= ceil(packets / maxBundlePackets)` bounded chunks for mega-payloads).
- **Bounded Bundle Chunking & Pacing:** `ConnectionTrafficShaper` caps single bundles at `128` packets (`network.max-bundle-packets`), enforces a `24 KiB/tick` per-viewer token bucket (`2x` burst), and paces multi-chunk bursts on the viewer's virtual `SerialPipeline` so `KeepAlive` and combat packets drain without event-loop stalls.
- **Backpressure Cosmetic Shedding:** Unwritable channels (`!PlatformBridge.isHandleWritable`) and over-budget cosmetic bursts shed `COSMETIC` packets (particles, ambient sounds) while always preserving `CRITICAL` entity lifecycle packets.
- **Shared Coalesce Deduplication:** `PacketFrameCoordinator`, `PacketSoundDispatcher`, and `PacketParticleDispatcher` must run `PlatformBridge.coalesceBounded(...)` **once** per distinct packet sequence across `N` identical viewers.
- **Stationary & Identical-State Suppression:** Unchanged entity positions and unchanged metadata fingerprints must emit **`0` packets**.
- **Sound Saturation Protection:** `PacketSoundDispatcher` enforces `<= 500` aggregated sounds per 50ms flush tick (retaining `CRITICAL`), `50ms` per-sound cooldowns, `0.64 * range^2` soft culling, `20`-token/s per-player bucket, and **1 bundled flush per viewer per tick**.
- **Targeted Despawn:** `VirtualEntityManager.despawnAll()` sends **`1` batched `ClientboundRemoveEntitiesPacket`** per affected viewer (never `O(entities * onlinePlayers)` broadcasts).

### B. Spatial, Memory & Scheduling Standards
- **Chunk-Bucketed Spatial Queries:** `PlayerSpatialIndex.nearby(...)` queries 16x16 chunk buckets (`O(local)`). Average query latency at `500` online players must remain **`< 1.0 ms`** in CI (typical `< 0.15 ms`) with **100% parity** against brute-force Euclidean distance.
- **Zero Per-Player Timer Tasks:** Never spawn per-player or per-entity periodic scheduler tasks; use shared central flushers or timestamp windows.
- **Zero Disconnect Leaks:** `handlePlayerQuit` / `forgetPlayer` / `forgetViewer` must leave zero retained viewer entries.

### C. Concurrency & Stress Thresholds
- **`SerialPipeline` Ordering:** `0` ordering inversions across `10,000` sequential tasks dispatched on `ExecutionMode.VIRTUAL`.
- **Concurrent Entity Churn:** `0` uncaught exceptions, deadlocks, or leaked active entities across multi-threaded entity creation, movement, viewer churn, world changes, and `despawnAll()`.
- **Sound Burst Resilience:** `10,000` concurrent burst dispatches across 16 threads must complete without unbounded queue growth or lost-cap enforcement.

---

## 6. Verification & Bottleneck Resolution Workflow

Every PR touching hot paths, concurrency, packets, or lifecycle must include:
1. **Unit & Lifecycle Tests** covering expected behavior, disconnect/world-change cleanup, and shutdown.
2. **Benchmark / Stress Coverage** in `core/src/test/java/me/stella/eidos/performance/PerformanceAndStressTest.java` (or a sibling test class in that package) for any new hot path or concurrent structure.
3. **Measured Before/After Numbers** in `perf(...)` commit messages.

### Bottleneck Triage Loop
1. **Reproduce offline:** Add a deterministic stress or benchmark test in `me.stella.eidos.performance`.
2. **Profile:** Measure allocation rate, lock contention, Netty flush/packet counts, and query latency (JFR / Spark in live Paper profiling).
3. **Fix root cause:** Eliminate off-thread Bukkit calls, redundant allocations, uncoalesced sends, or `O(N)` scans.
4. **Lock in regression gate:** Keep the benchmark/stress assertion in the test suite so future commits cannot regress it.

### Standard Build & Verification Commands
```powershell
# Run full reactor build, all unit/integration/performance tests, and shaded JAR packaging
mvn -B -o "-Dcook.skip=true" clean test package
```
Pass `-Deidos.nms.1_21_4=...`, `-Deidos.nms.1_21_11=...` if NMS server JARs are located outside `libs/nms/`.
