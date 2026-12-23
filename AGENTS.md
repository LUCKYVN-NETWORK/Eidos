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
  `execution`, `platform`, `runtime`, `effects`, `data`, `api`, `nms`, `nms-common`, `nms-2104`, `nms-2111`, `nms-263`, `cook-nms`, `cook-sfx`, `global`, `bench`, `deps`.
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
- `me.stella.eidos.api` — public service entrypoints (`EidosService`, `EidosScope`, `ScopeEntities`, `ScopeId`, `EidosRuntime`, `EidosConfig`)
- `me.stella.eidos.execution.{contract,engine,flow,primitive}` — execution modes, 3-lane engine, `LaneFlow` lane chains, `AtomicSlot`, `SerialPipeline`
- `me.stella.eidos.platform.{bridge,network,spatial,lifecycle}` — version bridges, traffic shaper & packet frames, spatial index, Bukkit lifecycle
- `me.stella.eidos.runtime.{entity,model,tracking}` — virtual entity types, immutable state/transform models, entity manager & move tracking
- `me.stella.eidos.effects.{sound,particle,hud}` — sound/particle dispatchers and requests, HUD patch DTOs
- `me.stella.eidos.effects.sfx` and `me.stella.eidos.effects.sfx.{codec,dsp,dictionary,runtime}` — consumer SFX API contracts, audio decoders, Fourier/dictionary SFX compilers, `.esdx`/`.eswb` dictionary & client mirror, and SFX runtime dispatcher
- `me.stella.eidos.data.{contract,registry}` — component keys, providers, thread policies, registry
- `me.stella.eidos.nms.common.{contract,compose,bridge}` — version-neutral packet facets, packet sequencing, and `ComposedPlatformBridge` (no server internals; see [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md))
- `me.stella.eidos.nms.{v1_21_4,v1_21_11,v26_3}` — thin per-version adapters

`PackageStructureRuleTest` enforces this rule in CI. Consumer packages (`api`, `execution.contract`, `effects.sound`, `effects.particle`, `runtime.entity`, `runtime.model`, `platform.spatial`, `platform.network`, `data.contract`) each carry a `package-info.java`.

---

## 4. Architecture & Concurrency Guardrails

1. **Zero Main-Thread Blocking:**
   - Never construct NMS packets, run spatial distance filtering, or perform disk/network I/O on the Bukkit main thread.
   - Use `EidosExecutor` (`ExecutionMode.SYNC`, `ASYNC`, `VIRTUAL`) with explicit hops: `switchLane(...)` for a single hop, a prebuilt `LaneFlow` started via `executor.start(...)` (or `executor.fire(...)` when nobody waits on the result) for multi-lane chains. Never wait on one lane for another; use `thenCompose` instead.
   - Never call `.join()` or `.get()` on a `SYNC` future from an `ASYNC` pool thread (pool starvation / shutdown deadlock risk), and never block on `ParticleDispatcher` futures inside an open `PacketFrame`.
   - The plugin that hosts the runtime (the standalone Eidos plugin, or a plugin that shades one) calls `EidosRuntime.close()` (or `shutdown()`: it closes every plugin scope, marks the executor shutting down, then closes the engine) in `onDisable`: Bukkit cancels a plugin's tasks at disable, so queued main-thread hops and pending `SYNC` statuses settle with `RejectedExecutionException` only through it. A status failed that way means the task never ran.
2. **Strict `core` ↔ `nms` Boundary:**
   - `core` (`eidos-core`) must have zero compile-time NMS or ProtocolLib dependencies; all NMS packets and connection handles remain opaque `Object`s behind `PlatformBridge`.
   - `nms/common` names no `net.minecraft`, `com.mojang`, CraftBukkit or Netty types and compiles without a server jar. Packet order and diffing live in its `compose` layer; each version module (`v1_21_4`, `v1_21_11`, `v26_3`) implements the `contract` facets against its own server jar and extends `ComposedPlatformBridge`.
   - Never shade `net.minecraft.*`, `org.bukkit.*`, `io.netty.*`, or `com.comphenix.*` into `global/target/Eidos.jar` or `global/target-26/Eidos-26.jar`. Keep `paperweight-mappings-namespace: mojang` in `MANIFEST.MF`.
3. **Resource & Lifecycle Hygiene:**
   - Track viewers strictly by `UUID` (never store `Player` references in long-lived sets/maps).
   - Every viewer-indexed state (`VirtualEntityManager`, `PacketSoundDispatcher`, `PacketFrameCoordinator`, `ClientProtocolGate`, `PlayerSpatialIndex`) must clean up on `PlayerQuitEvent` via `BukkitLifecycleBridge`.
   - Release manually allocated Netty buffers in `try/finally { buf.release(); }` and bound all NMS static caches.
   - Consumer-owned Eidos resources (tasks, virtual entities, components) go through `EidosService.scope(plugin)`, and other Eidos teardown is released in `scope.onClose(...)` hooks, not in `onDisable`: the scope closes before `onDisable` while the plugin's classes still load. Calling `scope(this)` again from `onDisable` throws `IllegalStateException` for that plugin instance, so keep the scope from `onEnable`.
   - Reload plugins built on Eidos only with `/plugman reload <Plugin>`; never `disable`/`enable` or `restart` them (Paper cannot re-enable a plugin from its closed jar), and never reload Eidos while dependents are enabled (`reload-guard.enabled`).
4. **Offline Unit Test Caveats (Paper 1.21+):**
   - Calling `org.bukkit.Sound` constants or `new ItemStack(Material.*)` without a booted Paper server throws `IllegalStateException: No RegistryAccess implementation found`. Use `SoundRequest.ofKey(...)` and test-stubbed `ItemStack`s in offline JVM tests.

---

## 5. API Design Rules

Mandatory conventions for everything a plugin can call. They describe what the code does and the tests enforce today.

### Ownership
- Consumer access goes through `EidosService.scope(plugin)`. Every resource a plugin owns (tasks, virtual entities, component registrations, close hooks) is created through the scope (`scope.executor()`, `scope.entities()`, `scope.register`, `scope.onClose`) and owned by it automatically. `scope.entities().destroyAll()` clears a scope's entities without closing it.
- `ScopeEntities.adopt` (from `ScopeId.RUNTIME`) and `ScopeEntities.transfer` (to another scope) are the only ways ownership moves. There are no `Object` owner keys and no scope-by-name lookup for consumers (`EidosRuntime.scope(String)` is `@ApiStatus.Internal`).

### Shape of the consumer API
- Consumer interfaces expose no engine lifecycle (`close`, `shutdown`, `flush`, `forget`, counters). Engine-only public members carry `@ApiStatus.Internal` (engine lifecycle on `EngineExecutor`, the dispatcher and entity classes' flush/shutdown/forget/diagnostic methods).
- What `ConsumerApiShapeTest` and `ConsumerSurfaceTest` enforce, exactly: no public method of `EidosService`, `EidosScope`, `ScopeEntities` or `ComponentLookup` takes or returns a plain `Object`; `EidosService` has no `entities` method and its only `scope` method takes a `Plugin`; `EidosScope.id()` returns `ScopeId`, `EidosScope` has no `track(Object)`, and `entities()` returns `ScopeEntities`; `EidosService.components()` returns a `ComponentLookup` with no register/unregister; `EidosExecutor` has none of `close`, `markShuttingDown`, `isClosed`, `reportUnhandled`, `tryExecute` and is not `AutoCloseable` (while `EngineExecutor` has them); `EidosService` has none of `executor`, `spatialIndex`, `hudBridge`, `worldBridge`, `itemNbtBridge`, and `players()` returns a `PlayerLocator` that only has `point`, `size` and `nearby`. The tests do not check `@ApiStatus.Internal` annotations, Javadoc, or the signature conventions below; reviewers do.

### Creation and registration are race-safe
- Creating an owned resource or registering a component claims it for the scope first, then checks the scope state, and undoes the claim (destroys the entity, unregisters the component) and throws `IllegalStateException` if the scope was closing. `close()` moves the scope to `CLOSING` before it scans for owned resources, so anything claimed after the scan necessarily sees `CLOSING` in its own check; checking first and claiming after would leave a window in which a resource is created after the scan and never released.
- Every new owned resource kind needs a race test in `me.stella.eidos.performance` (see `ScopeRaceStressTest`: creation, adoption, transfer and component registration against concurrent close) that fails when the check is removed.

### Signatures
- Order is target, then request, then range: `dispense(location, request, range)`, `dispense(worldId, x, y, z, request, range)`, `dispenseTo(players, request)`. The distance parameter is named `range` (blocks, a 3D sphere for sounds and particles; entity render range is horizontal).
- Area effects are fire-and-forget (`void`); player-targeted ones (`dispenseTo`) return `CompletableFuture<Integer>` with the number of players the effect was handed to for sending (not a delivery receipt: a congested connection can still shed cosmetic packets).
- Programmer errors (null arguments) throw `NullPointerException` via `Objects.requireNonNull`; state errors (closed scope, shutdown) throw `IllegalStateException`, except task submission: a closed scope's executor rejects with `RejectedExecutionException` (a failed handle from `submit`/`schedule*`, thrown by `execute`); an unloaded world or an offline recipient is skipped silently, never an exception.
- Prefer enums to magic ints (`ItemDisplay.ItemDisplayTransform`, `DisplayAppearance.Billboard`, `SoundPriority`, `ExecutionMode`); `TextAppearance.styleFlags` is the one remaining flag byte and has named constants plus boolean/alpha helpers (`hasShadow()`, `isSeeThrough()`, `hasDefaultBackground()`, `alpha()`, `Builder.alpha(int)`).
- Requests and models are immutable records with `of(...)` factories and `withX` withers or builders (`SoundRequest.of(...).withPriority(...)`, `ParticleRequest.of(...).forced()`, `Transform.builder()`).

### Documentation
- Every consumer-facing public type and method has Javadoc following the template: a first sentence stating purpose and result; behaviour and side effects (what is sent to clients, what is retained); a `Threading:` line (any thread or main only, what blocks, where callbacks complete); a `Lifecycle:` line (who owns the result, what happens after scope close or Eidos shutdown: throws, failed future, silent drop); failure behaviour via `@throws` and prose for silent drops and `null` meaning; `@param` with units and null rules; `@return` saying what a future's value means and when it completes. Say "at most" or "best effort" where the code is lossy and never promise what the code does not enforce. Getters need one line. Members marked `@ApiStatus.Internal` get one line saying they are engine-only.
- Usage examples live in the `package-info.java` of the package and are mirrored in `core/src/test/java/me/stella/eidos/api/ApiExamplesTest.java`, which compiles them against the current API and runs what can run offline. Change both together.
- The data layer only registers definitions and providers; never document `ComponentProvider.load/save`, `DataComponent.onAttach/onDetach` or `ThreadPolicy` as behaviour Eidos performs.

### Vanilla parity defaults
- Defaults reproduce vanilla: particles are not forced and not always shown (`ParticleRequest.of(...)`; opt in with `forced()` / `alwaysShown()`, whereas Paper's `World.spawnParticle` forces by default), item displays use `ItemDisplayTransform.FIXED`, entity visibility follows chunk and tracking range, and `client-view-limit` and `decimate-entity-updates` stay off. A new default that departs from vanilla needs an explicit opt-in.

---

## 6. Base Performance Standards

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

## 7. Verification & Bottleneck Resolution Workflow

Every PR touching hot paths, concurrency, packets, or lifecycle must include:
1. **Unit & Lifecycle Tests** covering expected behavior, disconnect/world-change cleanup, and shutdown.
2. **Benchmark / Stress Coverage** in `core/src/test/java/me/stella/eidos/performance/PerformanceAndStressTest.java` (or a sibling test class in that package) for any new hot path or concurrent structure.
3. **Measured Before/After Numbers** in `perf(...)` commit messages.

### Bottleneck Triage Loop
1. **Reproduce offline:** Add a deterministic stress or benchmark test in `me.stella.eidos.performance`.
2. **Profile:** Measure allocation rate, lock contention, Netty flush/packet counts, and query latency (JFR / Spark in live Paper profiling).
3. **Fix root cause:** Eliminate off-thread Bukkit calls, redundant allocations, uncoalesced sends, or `O(N)` scans.
4. **Lock in regression gate:** Keep the benchmark/stress assertion in the test suite so future commits cannot regress it.

### Patching, Edge-Case Probing & Adaptive Sequencing
- **Order by importance and dependency:** Map structural work from foundational contracts upward so every change builds on verified invariants. Implement and verify sequentially rather than batching speculative edits.
- **Adapt on test feedback:** Never follow an initial plan rigidly when tests uncover surprises or boundary tensions. Note unexpected findings immediately and reshape subsequent changes to match verified runtime behavior.
- **Assume breakage and probe edge cases:** Treat every change as likely to trigger unintended interactions; actively try to break it with adversarial inputs (nulls, empty/duplicate collections, NaN/boundary numbers, wrong-type calls, concurrent close/shutdown races).
- **Prefer simple, high-leverage patches:** Aim for the cleanest, least clunky implementation — simple designs that naturally cover broad edge-case surface through clear invariants rather than sprawling special-case branches.

### Standard Build & Verification Commands
```powershell
# Minecraft 1.21 line (default), JDK 21: full reactor build, all tests, global/target/Eidos.jar
mvn -B -o "-Dcook.skip=true" clean test package

# Minecraft 26 line, JDK 25: same, global/target-26/Eidos-26.jar
# (leave out -o the first time so Maven can download the 26.3 API)
mvn -B -o "-Dmc=26" "-Dcook.skip=true" clean test package
```
A change to `core`, `nms/common`, `global` or a POM must pass both lines. Pass `-Deidos.nms.1_21_4=...`, `-Deidos.nms.1_21_11=...`, `-Deidos.nms.26_3=...` if NMS server JARs are located outside `libs/nms/`.
