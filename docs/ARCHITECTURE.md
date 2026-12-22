# Eidos Architecture & Integration Guide

**Eidos** is the shared Java 21 infrastructure library and Paper/Leaf plugin for the LuckyVN Minecraft network (`1.21.4` – `1.21.11+`).

---

## 1. Phase 1 Audit Synthesis (Reference Repositories)

Eidos consolidates and hardens systems previously duplicated across five sibling repositories:

| Repository | Target & Build | Relevant Systems & Patterns |
|---|---|---|
| **Folle** | Leaf 1.21.4, single-module Maven | `ResilientScheduler` (3-lane), `PacketDistributor`, `PlayerPositionIndex`, `VirtualArmorStand` (1/4096 relative moves, pinned + view-capped culling), `FolleSoundDispatcher` / `FolleParticleProducer`, AST-patching component YAML store |
| **Sulfur** | Leaf 1.21.11, single-module Maven | `VirtualArmorStand`, `VirtualDisplayEntity` (dirty coalescing + per-viewer hashes), `VirtualSoundDispatcher` / `VirtualParticleProducer`, `SulfurDataComponent` (`heavy` vs light partial hydration) |
| **Creer** | Leaf 1.21.11, single-module Maven | `VirtualArmorStand`, `VirtualDisplayEntity`, `VirtualItem`, `CreerDataComponent`, atomic guild persistence |
| **Capybara** | Paper/Folia 1.21.4 / 1.21.8 / 1.21.11, multi-module Maven | `cook-nms` Paperclip extractor, multi-version `nms/v*` modules, Folia-aware scheduling, isolated thread pools |
| **EntityDisplay** | Paper/Leaf 1.21.4 / 1.21.11, multi-module Maven | `core` (zero NMS) ↔ `nms/v*` via opaque `Object` packets/handles, `PacketFrames` tick-scoped `ClientboundBundlePacket` coalescing, `ClientProtocolSupport` |

### Key Improvements Over Reference Implementations
1. **Version-Neutral `nms/common` (`ComposedPlatformBridge`)**: Packet sequencing, diffing and budgets are shared; packet construction lives in per-version facets compiled against each server jar (see `NMS_LAYERING.md`).
2. **Range-Bounded Binding (`PlatformBridgeLoader`)**: Each bridge declares the server version keys it accepts (`1.21.4` exactly; `1.21.11` and later hotfixes); candidates are tried newest first after `verifyCompatibility()`, and servers outside every range fail at enable with the supported keys listed.
3. **Chunk-Bucketed `PlayerSpatialIndex`**: Replaces `O(N)` full-player scans with 16x16 chunk-grid buckets (`O(local)`) and synchronizes snapshot updates so `seedPlayer`/`removePlayer` never race with periodic `SYNC` refreshes.
4. **Collision-Free Entity IDs**: `VirtualEntityIdAllocator` delegates to NMS `Entity.ENTITY_COUNTER` via `PlatformBridge.nextEntityId()`.
5. **Zero-Leak UUID Viewer Tracking**: All viewer sets store `UUID`s (never `Player` references) and `BukkitLifecycleBridge` cleans up entities, sound budgets, protocol gates, and pipelines on quit/world-change/respawn. Quit removes the player from the spatial index first, and `PacketFrameCoordinator.pipelineFor` only creates pipelines for viewers the index knows, so work still in flight at quit cannot recreate a departed viewer's pipeline.
6. **Coalesced Render Budgets**: `setPosition`, `addViewer` and the other visibility changes only mark the affected viewers dirty. One drainer on `ASYNC` (no per-player timers) handles them: changes made on the main thread are drained once when the tick ends, so a loop within one tick is never split across drains, and requests from other threads start at most once per 50 ms. Each drain makes one pass inside one `PacketFrame`: it sends the removes owed to each viewer as one packet naming all ids, settles queued despawns, flushes changed entities, then re-ranks each dirty viewer, so ranking and packet building stay off the main thread and each viewer gets at most one bundle per drain. Shutdown sends owed and in-flight removes synchronously. Frames deliver in the order they close, which can differ from the order entity updates were built when several threads record, so each move and metadata update is stamped per viewer and checked on the viewer's pipeline at delivery: a stale update is dropped, a delta that lost its predecessor is replaced by an absolute position, an update from before a respawn is dropped and dropped metadata is sent again in full. A despawn that loses its race to a re-add keeps the entity on the client. Visibility follows vanilla entity tracking: an unpinned entity is shown to a viewer when it is within the entity's range horizontally and the viewer's client holds the chunk it is in, and it is removed the moment either stops holding (no exit margin). The range (`virtual-entities.render-range`, default `vanilla`) is the entity type's `entity-tracking-range` from `spigot.yml` (armor stand `other` 64, item `misc` 96, displays `display` 128; per world, then `world-settings.default`, then these defaults), at most the viewer's send view distance x 16 blocks, which is read with the player's position on the main thread. A number overrides it for every entity without the send-distance limit and `0` is unlimited (both non-vanilla); `VirtualEntity.setRenderRange` overrides the type range per entity and stays limited by the send distance. Pinned entities ignore range and chunk. The chunks a client holds come from Paper's `PlayerChunkLoadEvent` and `PlayerChunkUnloadEvent` (main thread: a concurrent set update and a dirty mark), are kept per viewer for one world, and are dropped on quit and world change; players online when Eidos starts are seeded with `Player#isChunkSent` over the chunks within their send view distance, and a viewer with no chunk information is never gated, so missed events hide nothing. `virtual-entities.client-view-limit` (default `0`: no cap) is the only non-vanilla filter left on by choice: with a positive value the nearest entities win, and an entity already desired for a viewer ranks at `0.826 x` its squared distance (about a 10% distance margin) so entities near the cutoff do not flip in and out; the cap hides entities that are in range. The spatial snapshot refreshes every 100 ms, and after each refresh, off the main thread, every viewer that is in another world or 2 blocks horizontally from where it was last ranked is marked dirty (compared with the last ranking, so a slow walk adds up); `setPositionFast` marks an entity's viewers once it is 2 blocks from its last-ranked position. A viewer is also re-ranked when it changes chunk or world and on a same-world teleport (seeded with the destination), so walking past still entities keeps the nearest set. Spawns re-check, after claiming the viewer, that the viewer is still logical and the entity not destroyed, so a concurrent remove, quit or destroy never leaves an entity on the client. Measured on Paper 1.21.4 with 20 clients and 200 orbiting entities: main-thread move cost per tick 213 ms to 0.69 ms (p50), MSPT 217 ms to 2.2 ms; still entities send 0 packets (`EntityBudgetBenchmarkTest`, `RenderBudgetStressTest`).
7. **Bug Fixes**: Implements `createSoundPacketByKey` (`ResourceLocation` on `1.21.4`/`1.21.8`, `Identifier` on `1.21.11`), releases Netty buffers in `createPassengersPacket` (`try/finally { buf.release(); }`), bounds NMS caches (`1024`), uses atomic CAS in `AtomicSlot`, and emits `paperweight-mappings-namespace: mojang` in `MANIFEST.MF`.

---

## 2. Module & Package Structure

```text
Eidos/
├── cook-nms/                  # Optional Paperclip/Leaper Mojang-mapped jar extractor
├── core/                      # Zero-NMS, offline-testable engine & public APIs
│   └── me.stella.eidos/
│       ├── api/               # EidosService, EidosScope, ScopeEntities, ScopeId, EidosRuntime, EidosConfig
│       ├── execution/{contract,engine,flow,primitive}
│       ├── platform/{bridge,network,spatial,lifecycle}
│       ├── runtime/{entity,model,tracking}
│       ├── effects/{sound,particle,hud}
│       └── data/{contract,registry}
├── nms/
│   ├── common/                # contract + compose + ComposedPlatformBridge (version-neutral; see NMS_LAYERING.md)
│   ├── v1_21_4/               # PaperBridge2104 (composed facets: packet, metadata, network, codec)
│   └── v1_21_11/              # PaperBridge2111 (composed facets: packet, metadata, network, codec)
└── global/                    # Shaded plugin jar (me.stella.Eidos + plugin.yml + config.yml)
```

---

## 3. Execution & Concurrency Model

- **Three Lanes (`ExecutionMode`)**:
  - `SYNC`: Main server thread via `SyncDispatcher` (`Bukkit.isPrimaryThread()` fast path).
  - `ASYNC`: Bounded daemon thread pool (`eidos-async-*`) for CPU-bound async work.
  - `VIRTUAL`: Java 21 virtual threads (`eidos-virtual-*`) with automatic `ExecutionContext` `ClassLoader` propagation for I/O, spatial filtering, packet assembly, and Netty writes.
- **Timer Isolation**: `ScheduledThreadPoolExecutor` (`eidos-timer-*`) only triggers scheduling and dispatches work onto `ASYNC` or `VIRTUAL` with `inFlight` non-overlap guards.
- **Consumer vs engine executor**: plugins see `EidosExecutor` (from `EidosScope.executor()`), which has no lifecycle; `EngineExecutor` (`@ApiStatus.Internal`) adds `close`, `markShuttingDown`, `isClosed`, `reportUnhandled` and `tryExecute`, and is held only by the engine, `ScopedExecutor` and the dispatchers.
- **Explicit Lane Hops**: `EidosExecutor.switchLane(source, lane, fn)` is the one-off hop; `EidosExecutor.assertMainThread(op)` protects main-thread-only Bukkit operations.
- **Lane Chains (`LaneFlow`)**: an immutable, typed, reusable chain of lane-pinned items (`thenApply`, `thenAccept`, `thenRun`, `thenCompose`, `exceptionally`) started with `executor.start(flow[, input])` or `startAfter(flow, source)`.
  - One run allocates one run object and one result future; consecutive items on one lane run inline, a lane change costs one dispatch, and a `SYNC` item reached on the main thread runs in place.
  - `thenCompose` parks the run on the returned stage without holding a thread. The first failure skips to the next `exceptionally` handler. `cancel()` stops before the next item and cancels an awaited stage.
  - A lane that rejects work, or an engine closing while a run is queued (`AbandonableTask`), fails the run with `RejectedExecutionException` instead of leaving it pending.
  - The starter's context `ClassLoader` is captured once and installed around every item.
  - `executor.fire(flow[, input[, onFailure]])` runs a flow nobody waits on with no result future; unhandled failures go to `onFailure` or `EngineExecutor.reportUnhandled` (logged by the engine). `PlayerSpatialIndex` refreshes this way: capture on `SYNC`, build and publish on `VIRTUAL`.
  - A single hop that needs no result can implement `AbandonableTask` and go through `tryExecute` (one object per hop); `PacketFrameCoordinator` hands each frame to the virtual lane this way.
- **Per-Viewer Ordering**: `SerialPipeline` guarantees strict per-viewer FIFO delivery without blocking callers.
- **Main-Thread `SYNC` Queue**: `BukkitSyncDispatcher` runs main-thread callers in place; off-main hops go through one `ConcurrentLinkedQueue` drained by a single on-demand Bukkit task (no idle timer, one scheduler task per burst rather than per hop).
  - Hops run FIFO with per-task failure isolation. Each drain runs only the work queued when it started, so a busy producer cannot hold the tick.
  - Measured against Paper 1.21.4's `CraftScheduler` (producer off-main, 0 or 500 background timers): main-thread cost per hop 170-280 ns as one Bukkit task per hop vs 13-17 ns drained at 1,000 hops/tick and 18-57 ns at 100; producer allocation 120 B vs 73 B per hop. At 10 hops/tick the difference is within noise.
  - `markShuttingDown()` fails queued hops and pending `scheduleSync` / periodic statuses with `RejectedExecutionException`. Bukkit cancels a plugin's tasks at disable and never completes their futures, so consumers must call `EidosRuntime.close()` in `onDisable`. Each hop runs or is refused exactly once, including hops racing shutdown.
  - Fire-and-forget `SYNC` hops are wrapped (`SyncHop`) so an `AbandonableTask` dropped unrun is told it was abandoned. Bukkit calls go through a package-private `MainThreadHost` seam so the queue is tested offline.
- **Main-Thread `VIRTUAL` Spawner**: a `VIRTUAL` dispatch from the main thread is queued for one spawner virtual thread that starts the task threads in queue order; other threads start virtual threads directly, so creation stays parallel under load. The caller's context `ClassLoader` is captured on the calling thread.
  - Main-thread caller cost is ~120 B and 80-130 ns per dispatch (direct start: ~600 B, ~1.4 us); idle start latency p50 is 18-37 us (direct: 10-16 us).
  - `close()` drains the queue and settles each unstarted task exactly once.
- **Close Settlement**: every status the engine hands out completes by `close()`. A one-shot status failed with `RejectedExecutionException` by close means the task never ran.
  - `submit` hands pools a `StatusTask` (a `FutureTask`, keeping JDK cancel/interrupt semantics) that close fails when dropped unrun.
  - One-shot timers carry a `PENDING` / `DISPATCHED` / `SETTLED` state decided by one CAS and register a settler before scheduling, so close finds every earlier timer and later ones are rejected and settled on the spot. The settlers registry is touched only by `schedule*` calls, not `submit` / `execute`.
  - Periodic statuses fail when stopped. An `AbandonableTask` dropped unrun (a `LaneFlow` run, the `PacketFrameCoordinator` frame job) is told it was abandoned.

---

## 3a. Plugin Scopes & Reload Guard

Paper disables a plugin as `PluginDisableEvent` → the plugin's `onDisable` → its class loader closes → its tasks are cancelled and listeners unregistered. Anything still running after `onDisable` returns fails ("zip file closed"). PlugManX `reload` is unload + load with a fresh class loader and does not reload dependents; `disable` then `enable`, and `restart`, cannot work because a disabled plugin cannot be re-enabled from its closed jar.

- **Scope per plugin (`EidosScope`)**: `EidosService.scope(Plugin)` returns the one open `PluginScope` of a plugin, created on first use. `PluginScopes` keys scopes by lower-cased plugin name, so no `Plugin` reference is retained for the scope itself. A scope that closed manually is replaced by a fresh one on the next call; if the previous one is still closing, `scope(...)` waits for it (bounded) first. `EidosRuntime.scope(String)` is `@ApiStatus.Internal` (hosts and tests that have no `Plugin`); consumers cannot name a scope.
- **Ownership by `ScopeId`**: every scope has a `ScopeId` (plugin name plus a runtime-unique generation; compared by identity). Entities and component registrations carry the id of their owner; `ScopeId.RUNTIME` owns what Eidos itself creates and is never closed by a plugin scope. `VirtualEntityManager.destroyOwnedBy(id)` and `ComponentRegistry.unregisterOwnedBy(id)` touch only that scope's resources. A reloaded plugin gets a new generation and cannot collide with its predecessor's leftovers. There is no `Object` owner key anywhere in the API.
- **Scope-owned creation**: consumers create entities only through `scope.entities()` (`createArmorStand`, `createTextDisplay`, `createBlockDisplay`, `createItemDisplay`, `createItem`); the entity is owned from the moment it exists and its content is fixed before it can become visible, so the first spawn already carries it. The old `track(entity)` and the service-level entity and executor accessors are gone.
- **Ownership moves**: `adopt(entity)` takes an entity owned by `ScopeId.RUNTIME`; `transfer(entity, targetScope)` hands one this scope owns to another scope (for example another plugin's). Both are single compare-and-set owner changes (`transferOwner(from, to)`) and are the only ways ownership moves. Each uses claim-then-check: the owner changes first, then the target's state is checked; if the target was already closing, the claim is undone (and the entity destroyed if the source scope closed meanwhile), so an entity is owned by exactly one scope or destroyed, never by nobody.
- **Scoped executor**: `ScopedExecutor` is a revocable view of the shared `EngineExecutor`; plugins see it as an `EidosExecutor`. It tracks its own scheduled handles and running-task count. `close(wait)` refuses new work, cancels delayed and periodic tasks, skips queued tasks that have not started (statuses fail with `RejectedExecutionException`), and waits for running ones. After close, `submit`/`schedule*` return an already-failed handle and `execute` throws `RejectedExecutionException`. The shared executor and other plugins' work are unaffected.
- **Executor split**: `EidosExecutor` is the consumer contract (lanes, `submit`/`schedule*`, `start`/`fire`/`startAfter`, `switchLane`, `metrics`). `EngineExecutor` (`@ApiStatus.Internal`) adds `close`, `markShuttingDown`, `isClosed`, `reportUnhandled`, `tryExecute`; only the engine and the dispatchers hold it, while `ScopedExecutor` implements `EidosExecutor` directly with a private internal bridge for `LaneFlow` (`ConsumerSurfaceTest` verifies that neither `EidosExecutor` nor `ScopedExecutor` exposes `EngineExecutor` or `AutoCloseable`). `LaneFlow.startOn/fireOn/startAfter` are `@ApiStatus.Internal`; plugins use the `EidosExecutor` methods.
- **Close order**: hooks, then executor, then entities, then components.
  - Hooks (`onClose`, last registered first, failures logged and isolated) run first while the scope's executor still accepts work, so a hook may cancel or flush its own tasks. Hooks added after close started run at once on the caller.
  - The executor closes next so no task of the plugin can create entities or components after they are swept; the wait is 2 s and a warning is logged if tasks outlive it.
  - Entities despawn after that (one batched remove packet per viewer), then components unregister so the reloaded plugin can register the same ids.
  - Creation and registration claim first and check the scope state after (`PluginScope.checked`, `register`): `close()` moves the state to `CLOSING` before it scans for owned entities, so a resource registered after the scan passed it reads `CLOSING` in its creator's own check and is destroyed or unregistered there, and the call throws `IllegalStateException`. Retiring an entity is idempotent, so a scan and a creator reaching the same entity never send two removals. `ScopeRaceStressTest` fails when the check is removed.
  - Close runs on the calling thread (the one firing `PluginDisableEvent`, normally main) and blocks up to the close wait. The first closer does the work; a concurrent closer on another thread waits for it (close wait plus a 1 s margin); a close from inside a hook returns at once. `close` is idempotent.
- **Timing**: `PluginScopes` listens to `PluginDisableEvent` at `MONITOR` and closes the scope there, before the owner's `onDisable`, while its classes still load. By `onDisable` the scope already refuses new work. `close()` is idempotent and may also be called manually.
- **`scope()` after disable**: before closing, `PluginScopes` records the disabled `Plugin` instance (weakly, by identity). `scope(plugin)` for that same instance throws `IllegalStateException` with a message that points at `onClose` hooks, so a plugin that asks for its scope again from `onDisable` fails loudly instead of getting a scope that is already doomed. A reloaded plugin is a different object and gets a fresh scope. Recording happens before the close, so a racing `scope()` cannot slip a new scope in behind it.
- **Runtime shutdown**: `EidosRuntime.shutdown()` calls `PluginScopes.closeAll()` before `markShuttingDown()`, so consumer hooks and tasks run against a live runtime. `closeAll` uses immediate removal (`close(true)`): entity removals are sent on the calling thread because the viewer pipelines are cleared right after and queued pipeline work may never run. After `closeAll`, `scope(...)` throws `IllegalStateException`.
- **Engine close wait**: `ResilientExecutionEngine.close()` waits up to 3 s by default for running tasks and logs a warning if they outlive it. The wait is skipped when `close()` is called from one of the engine's own threads, which cannot wait for itself.
- **Reload guard (`ReloadGuard`)**: a `HIGHEST`-priority listener on `PlayerCommandPreprocessEvent`, `ServerCommandEvent` and `RemoteServerCommandEvent` (RCON has its own handler list, so the console handler never sees it) for `plugman` / `plugmanx` (namespaced or not).
  - Cancels `reload`, `unload` and `disable` naming Eidos, and `reload all|*`, while `EidosRuntime.dependents()` is non-empty. Dependents are enabled plugins declaring Eidos in `depend` / `softdepend`, plus plugins with an open scope.
  - Always cancels `restart` naming Eidos. Other commands are untouched; an evaluation error allows the command.
  - Registered only when the runtime has an owner plugin and `reload-guard.enabled` (default `true`) is set.
  - Consumers reload with `/plugman reload <Consumer>`; updating Eidos with dependents present needs a server restart.

---

## 3b. Delivery Facts (Frames, Sounds, Particles, HUD, Visibility)

What Eidos actually sends, and when. These are the facts the public Javadoc and README rely on.

- **Packet frames are thread-local.** `openPacketFrame()` stores the frame's op list in a `ThreadLocal`; a nested call on the same thread returns `PacketFrame.NOOP` and only the outermost close submits. Work on other threads is not in the frame, and a frame must be closed on the opening thread (the close only clears the thread-local if it is that thread's). Close hands the frame to the virtual lane (`tryExecute`); if the lane refuses it, the frame's packets are dropped and its futures settle.
- **What joins a frame**: entity updates and destroys for entities that already have rendered viewers (`scheduleFlush` flushes into the open frame instead of queueing for the shared drain), and particles dispensed on that thread (`addArea` / `addTargeted`). A particle future created inside a frame completes only after the frame builds, so blocking on it before closing the frame deadlocks the caller.
- **Sounds never join a frame.** `PacketSoundDispatcher` queues area sounds in a map keyed by sound, category, 0.5-block cell, and volume/pitch buckets, and flushes every 50 ms on its own task; `dispenseTo` sends immediately on the effect lane and skips merging, cooldown and the token bucket.
- **Sound drop rules** (flush path): per-tick cap drops lowest priority first (`CRITICAL` kept); per viewer, `AMBIENT` is shed under any congestion (level not green or channel unwritable), `IMPORTANT` under red or critical congestion, `CRITICAL` never; an `IMPORTANT` sound beyond `sqrt(0.64)` of its range is treated as `AMBIENT` for that viewer; except `CRITICAL`, a 50 ms per-player, per-sound cooldown and a 20-token, 20/s per-player bucket apply. The counts returned by `dispenseTo` are players handed to the traffic shaper; the shaper can still shed afterwards.
- **Particles** are `COSMETIC`: unframed ones queue (at most 4096 pending batches) and flush every 50 ms with the cosmetic packet budget of `ConnectionTrafficShaper`; framed ones go out with the frame. `ParticleRequest.of(...)` defaults to `overrideLimiter=false`, `alwaysShow=false` (vanilla gameplay particles, whereas Paper's `World.spawnParticle` forces by default); `forced()` and `alwaysShown()` opt in.
- **HUD**: `HudPacketBridge` and `BossBarPatch` build title, action-bar and boss-bar packets in the bridge, but no Eidos system sends them; delivery is the caller's. They are not part of frames.
- **Ranges** of sounds and particles are 3D spheres around the point (`PlayerSpatialIndex.nearby`); entity render range is horizontal. `PlayerLocator` snapshots are immutable, readable from any thread, and at most one refresh period (100 ms by default) old.
- **Entity visibility**: a viewer sees an entity only if it was added with `addViewer`, the entity is visible and not destroyed, the viewer is not blacklisted (globally or per entity), the viewer is online in the entity's world, and display entities need a 1.19.4+ client (`ClientProtocolGate`). Unless the viewer is pinned (`pinViewer`): the client holds the chunk, the entity is within its horizontal render range, and it is inside the client view limit. Pinning skips only the last three checks.
- **Display changes reach existing viewers**: `setBlock`, `setItem` and `setTeleportDuration` mark metadata dirty like transform and appearance changes, and a resync re-sends content and teleport duration.
- **Global viewer blacklist** is dropped when the player quits (`handlePlayerQuit`).

---

## 4. Integration Instructions

### Mode A: Standalone Shared Plugin (Recommended for LuckyVN Network)
1. Add `depend: [Eidos]` to your plugin's `plugin.yml`.
2. Add `me.stella:eidos-core:2026.12` with `<scope>system</scope>` pointing at a local `libs/Eidos.jar` in your `pom.xml` (until published to a remote repository).
3. Obtain `EidosService` from Bukkit's `ServicesManager` (or `Eidos.service()`):

```java
EidosService eidos = Bukkit.getServicesManager().load(EidosService.class);
EidosScope scope = eidos.scope(this);   // in onEnable; create everything through it
```

Release Eidos-related resources in `scope.onClose(...)` hooks: the scope closes on `PluginDisableEvent`, before `onDisable`, and `eidos.scope(this)` from `onDisable` throws `IllegalStateException`.

### Mode B: Embedded Shaded Library
1. Add `me.stella:eidos-core` and `me.stella:eidos-nms-*` (or shade `Eidos`) into your plugin.
2. Create and manage an `EidosRuntime` tied to your plugin's lifecycle:

```java
EidosRuntime runtime = EidosRuntime.builder(this)
        .config(EidosConfig.defaults())
        .build();
runtime.start();
// ... onDisable:
runtime.shutdown();
```

### Using Packet Frames for Entity and Particle Coalescing
```java
try (PacketFrame frame = eidos.openPacketFrame()) {   // closed on this same thread
    armorStand.setPosition(nextPos);                  // entity with rendered viewers: joins the frame
    eidos.particles().dispenseBatch(worldId, x, y, z, particles, 32.0);   // joins too
}
```
Sounds do not join a frame; see section 3b.

---

## 5. Known Limitations & Compatibility Constraints

- **Java 21+** is required (virtual threads, records, pattern matching).
- **Mojang-mapped Paper/Leaf 1.21.4 – 1.21.11+** is targeted (`paperweight-mappings-namespace: mojang` is set in `MANIFEST.MF`). Spigot-reobfuscated servers are not supported.
- **Folia**: not supported. `plugin.yml` does not declare `folia-supported`, and Eidos no longer detects the platform; `BukkitSyncDispatcher` and `PlayerSpatialIndex` use `Bukkit.getScheduler()` and `Bukkit.getOnlinePlayers()`, which regionized servers do not allow.
- **Client Protocol Gate**: Display entities require client protocol `>= 762` (1.19.4+), checked optionally via `ProtocolLib` when installed.

---

## 6. Component-Based Data Layer

`me.stella.eidos.data` establishes the foundational contracts (`ComponentKey`, `DataComponent`, `ComponentProvider`, `ComponentLookup`, `ComponentRegistry`, `ThreadPolicy`) without prematurely imposing a heavy ECS framework.

**Current status**: implemented is only registration. A plugin registers keys and providers through `EidosScope.register` / `registerProvider`, the registry rejects duplicate ids and types, releases a scope's registrations when it closes, and exposes a read-only `ComponentLookup`. Not implemented, and not called anywhere: `ComponentProvider.load` / `save`, `DataComponent.onAttach` / `onDetach`, and `ThreadPolicy` enforcement (the policy is stored on the key only). Nothing is persisted and no component instances are created or attached by Eidos. Public Javadoc and the README say so; do not describe the data layer as persistence.

Deferred, in order of intent:

1. `PlayerDataContainer` / `EntityDataContainer` with RAM-SSOT per-UUID locking (`CommitLocks`), `loadPolicy` (`CORE_LOGIN` vs `ON_DEMAND` vs `INDEX_ONLY`), and lifecycle hooks (`AsyncPlayerPreLoginEvent` / `PlayerQuitEvent`).
2. Pluggable storage backends:
   - AST-patching YAML store (preserving comments & unowned sections from Folle).
   - Binary/SQLite/SQL adapters via `ComponentProvider`.
   - Sliced background autosave & two-pass bounded emergency shutdown flush.
