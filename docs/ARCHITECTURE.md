# Eidos Architecture & Integration Guide

**Eidos** is the shared Java infrastructure library and Paper/Leaf plugin for the LuckyVN Minecraft network (`1.21.4` and `1.21.11+` on Java 21, `26.3` on Java 25, built as [two lines](NMS_LAYERING.md#build-lines)).

New here? [README.md](README.md) in this folder says which document answers what, and what is still open.

| Section | Read it for |
|---|---|
| [1](#1-origin--key-decisions) | Why Eidos exists and the decisions everything else relies on |
| [2](#2-module--package-structure) | Where code lives |
| [3](#3-execution--concurrency-model) | Lanes, `LaneFlow`, main-thread queue, shutdown settlement |
| [4](#4-plugin-scopes--reload-guard) | Ownership, close order, plugin reloads |
| [5](#5-delivery-facts-frames-sounds-particles-hud-visibility) | What is actually sent to clients, and when |
| [6](#6-entity-visibility--render-budget) | Who sees a virtual entity, and how changes are drained |
| [7](#7-sfx-engine-experimental) | Turning audio files into vanilla sound sequences |
| [8](#8-integration-instructions) | Using Eidos from a plugin |
| [9](#9-known-limitations--compatibility-constraints) | Supported platforms |
| [10](#10-component-based-data-layer) | What the data layer does and does not do yet |

---

## 1. Origin & Key Decisions

Eidos replaces systems that were duplicated across five sibling projects: **Folle** and **Creer**/**Sulfur** (Leaf, single module: three-lane scheduler, virtual armor stands and displays, sound and particle dispatchers, component storage), **Capybara** (multi-version `nms/v*` modules, `cook-nms`) and **EntityDisplay** (`core` without NMS, opaque packets, tick-scoped bundles). When a design here looks unusual, those are the implementations it was measured against.

1. **Version-neutral `nms/common` (`ComposedPlatformBridge`)**: packet sequencing, diffing and budgets are shared; packet construction lives in per-version facets compiled against each server jar (see [NMS_LAYERING.md](NMS_LAYERING.md)).
2. **Range-bounded binding (`PlatformBridgeLoader`)**: each bridge declares the server version keys it accepts (`1.21.4` exactly; `1.21.11` and later 1.21 releases; `26.3` and its patch releases); candidates are tried newest first after `verifyCompatibility()`, and servers outside every range fail at enable with the supported versions listed. A JAR that lacks the matching bridge says which JAR to install.
3. **Chunk-bucketed `PlayerSpatialIndex`**: 16x16 chunk-grid buckets (`O(local)`) replace full-player scans, and snapshot updates are synchronized so `seedPlayer`/`removePlayer` never race with periodic `SYNC` refreshes.
4. **Collision-free entity ids**: `VirtualEntityIdAllocator` delegates to NMS `Entity.ENTITY_COUNTER` via `PlatformBridge.nextEntityId()`.
5. **UUID viewer tracking**: viewer sets store `UUID`s, never `Player` references, and `BukkitLifecycleBridge` cleans up entities, sound and SFX state, protocol gates and pipelines on quit, world change and respawn. Quit removes the player from the spatial index first, and `PacketFrameCoordinator.pipelineFor` only creates pipelines for viewers the index knows, so work still in flight at quit cannot recreate a departed viewer's pipeline.
6. **Render budgets off the main thread**: visibility changes only mark viewers dirty and one shared drainer does the work (section 6).
7. **Bounded native resources**: Netty buffers are released in `try/finally`, NMS caches are capped at `1024` entries, and `MANIFEST.MF` carries `paperweight-mappings-namespace: mojang`.

---

## 2. Module & Package Structure

```text
Eidos/
├── cook-nms/                  # Optional Paperclip/Leaper Mojang-mapped jar extractor
├── cook-sfx/                  # Optional builder of the vanilla sound dictionary (vanilla.esdx); not shipped
├── core/                      # Zero-NMS, offline-testable engine & public APIs
│   └── me.stella.eidos/
│       ├── api/               # EidosService, EidosScope, ScopeEntities, ScopeSfx, ScopeId, EidosRuntime, EidosConfig
│       ├── execution/{contract,engine,flow,primitive}
│       ├── platform/{bridge,network,spatial,lifecycle}
│       ├── runtime/{entity,model,tracking}
│       ├── effects/{sound,particle,hud}
│       ├── effects/sfx/       # SfxDispatcher, SfxRequest, SfxId, SfxConfig + {codec,dsp,dictionary,runtime}
│       └── data/{contract,registry}
├── nms/
│   ├── common/                # contract + compose + ComposedPlatformBridge (version-neutral; see NMS_LAYERING.md)
│   ├── v1_21_4/               # PaperBridge2104 (composed facets: packet, metadata, network, codec)
│   ├── v1_21_11/              # PaperBridge2111 (composed facets: packet, metadata, network, codec)
│   └── v26_3/                 # PaperBridge263 (same facets; built only by the -Dmc=26 line)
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

## 4. Plugin Scopes & Reload Guard

Paper disables a plugin as `PluginDisableEvent` → the plugin's `onDisable` → its class loader closes → its tasks are cancelled and listeners unregistered. Anything still running after `onDisable` returns fails ("zip file closed"). PlugManX `reload` is unload + load with a fresh class loader and does not reload dependents; `disable` then `enable`, and `restart`, cannot work because a disabled plugin cannot be re-enabled from its closed jar.

- **Scope per plugin (`EidosScope`)**: `EidosService.scope(Plugin)` returns the one open `PluginScope` of a plugin, created on first use. `PluginScopes` keys scopes by lower-cased plugin name, so no `Plugin` reference is retained for the scope itself. A scope that closed manually is replaced by a fresh one on the next call; if the previous one is still closing, `scope(...)` waits for it (bounded) first. `EidosRuntime.scope(String)` is `@ApiStatus.Internal` (hosts and tests that have no `Plugin`); consumers cannot name a scope.
- **Ownership by `ScopeId`**: every scope has a `ScopeId` (plugin name plus a runtime-unique generation; compared by identity). Entities and component registrations carry the id of their owner; `ScopeId.RUNTIME` owns what Eidos itself creates and is never closed by a plugin scope. `VirtualEntityManager.destroyOwnedBy(id)` and `ComponentRegistry.unregisterOwnedBy(id)` touch only that scope's resources. A reloaded plugin gets a new generation and cannot collide with its predecessor's leftovers. There is no `Object` owner key anywhere in the API.
- **Scope-owned creation**: consumers create entities only through `scope.entities()` (`createArmorStand`, `createTextDisplay`, `createBlockDisplay`, `createItemDisplay`, `createItem`); the entity is owned from the moment it exists and its content is fixed before it can become visible, so the first spawn already carries it. The old `track(entity)` and the service-level entity and executor accessors are gone.
- **Ownership moves**: `adopt(entity)` takes an entity owned by `ScopeId.RUNTIME`; `transfer(entity, targetScope)` hands one this scope owns to another scope (for example another plugin's). Both are single compare-and-set owner changes (`transferOwner(from, to)`) and are the only ways ownership moves. Each uses claim-then-check: the owner changes first, then the target's state is checked; if the target was already closing, the claim is undone (and the entity destroyed if the source scope closed meanwhile), so an entity is owned by exactly one scope or destroyed, never by nobody.
- **Scoped executor**: `ScopedExecutor` is a revocable view of the shared `EngineExecutor`; plugins see it as an `EidosExecutor`. It tracks its own scheduled handles and running-task count. `close(wait)` refuses new work, cancels delayed and periodic tasks, skips queued tasks that have not started (statuses fail with `RejectedExecutionException`), and waits for running ones. After close, `submit`/`schedule*` return an already-failed handle and `execute` throws `RejectedExecutionException`. The shared executor and other plugins' work are unaffected.
- **Executor split**: `EidosExecutor` is the consumer contract (lanes, `submit`/`schedule*`, `start`/`fire`/`startAfter`, `switchLane`, `metrics`). `EngineExecutor` (`@ApiStatus.Internal`) adds `close`, `markShuttingDown`, `isClosed`, `reportUnhandled`, `tryExecute`; only the engine and the dispatchers hold it, while `ScopedExecutor` implements `EidosExecutor` directly with a private internal bridge for `LaneFlow` (`ConsumerSurfaceTest` verifies that neither `EidosExecutor` nor `ScopedExecutor` exposes `EngineExecutor` or `AutoCloseable`). `LaneFlow.startOn/fireOn/startAfter` are `@ApiStatus.Internal`; plugins use the `EidosExecutor` methods.
- **Close order**: hooks, then executor, then SFX playbacks and sequences, then entities, then components.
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

## 5. Delivery Facts (Frames, Sounds, Particles, HUD, Visibility)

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

## 6. Entity Visibility & Render Budget

**Rule.** Visibility follows vanilla entity tracking. An unpinned entity is shown to a viewer when it is within the entity's range horizontally **and** the viewer's client holds the chunk it is in. It is removed the moment either stops holding (no exit margin). Pinned entities ignore range and chunk.

**Range.** `virtual-entities.render-range` (default `vanilla`) uses the entity type's `entity-tracking-range` from `spigot.yml` (armor stand `other` 64, item `misc` 96, displays `display` 128; per world, then `world-settings.default`, then these defaults), at most the viewer's send view distance x 16 blocks, which is read with the player's position on the main thread. A number overrides it for every entity without the send-distance limit and `0` is unlimited (both non-vanilla). `VirtualEntity.setRenderRange` overrides the type range per entity and stays limited by the send distance.

**Chunks a client holds.** They come from Paper's `PlayerChunkLoadEvent` and `PlayerChunkUnloadEvent` (main thread: a concurrent set update and a dirty mark), are kept per viewer for one world, and are dropped on quit and world change. Players online when Eidos starts are seeded with `Player#isChunkSent` over the chunks within their send view distance. A viewer with no chunk information is never gated, so missed events hide nothing.

**Optional cap.** `virtual-entities.client-view-limit` (default `0`: no cap) is non-vanilla: with a positive value the nearest entities win and entities in range can be hidden. An entity already desired for a viewer ranks at `0.826 x` its squared distance (about a 10% distance margin) so entities near the cutoff do not flip in and out.

**Draining.**
- `setPosition`, `addViewer` and the other visibility changes only mark the affected viewers dirty. One drainer on `ASYNC` (no per-player timers) handles them. Changes made on the main thread are drained once when the tick ends, so a loop within one tick is never split across drains; requests from other threads start at most once per 50 ms.
- Each drain makes one pass inside one `PacketFrame`: it sends the removes owed to each viewer as one packet naming all ids, settles queued despawns, flushes changed entities, then re-ranks each dirty viewer. Each viewer gets at most one bundle per drain. Shutdown sends owed and in-flight removes synchronously.
- The spatial snapshot refreshes every 100 ms. After each refresh, off the main thread, every viewer in another world or 2 blocks horizontally from where it was last ranked is marked dirty (compared with the last ranking, so a slow walk adds up). `setPositionFast` marks an entity's viewers once it is 2 blocks from its last-ranked position. A viewer is also re-ranked when it changes chunk or world and on a same-world teleport (seeded with the destination).

**Ordering.** Frames deliver in the order they close, which can differ from the order entity updates were built when several threads record. Each move and metadata update is therefore stamped per viewer and checked on the viewer's pipeline at delivery:
- a stale update is dropped, and a delta that lost its predecessor is replaced by an absolute position;
- an update from before a respawn is dropped, and dropped metadata is sent again in full;
- a despawn that loses its race to a re-add keeps the entity on the client;
- spawns re-check, after claiming the viewer, that the viewer is still logical and the entity not destroyed, so a concurrent remove, quit or destroy never leaves an entity on the client.

**Measured** on Paper 1.21.4 with 20 clients and 200 orbiting entities: main-thread move cost per tick 213 ms to 0.69 ms (p50), MSPT 217 ms to 2.2 ms; still entities send 0 packets (`EntityBudgetBenchmarkTest`, `RenderBudgetStressTest`).

---

## 7. SFX Engine (Experimental)

`me.stella.eidos.effects.sfx` compiles a `.wav`, `.mp3` or Ogg Vorbis file into a sequence of vanilla sound events and plays it without a resource pack. What sounds good, what does not and which ideas were rejected is in [SFX_RESEARCH.md](SFX_RESEARCH.md); usage and all config keys are in the wiki page *Synthesized SFX*. This section covers how the shipped code works.

### 7.1 Constraints everything follows from

- The client clamps pitch to `[0.5, 2.0]`, and pitch is resampling speed: twice the pitch is half the duration.
- Gain stops at `1.0`. Larger values only extend the audible radius (`16 * max(1, volume)` blocks for note blocks).
- Sounds start on 50 ms ticks. A started sound cannot be stopped, faded or bent, so a held or gliding tone has to be retriggered, and each retrigger has its own attack.
- The client has about 247 sound sources, shared with everything else it plays.

### 7.2 Flow

```text
load:  file -> size check -> SHA-256 -> .esfx cache hit? ----------------------------+
                                          | miss                                      |
                                          v                                           v
               CPU gate -> decode -> 24 kHz mono -> DictionarySfxCompiler --> CompiledSfx -> SfxRegistry
                                                    or FourierSfxCompiler       (also written to the cache)

play:  dispense/dispenseTo -> ActivePlayback -> 50 ms cursor -> voices per viewer -> shed -> coalesce -> 1 bundle
```

| Package | Main classes | Responsibility |
|---|---|---|
| root | `SfxDispatcher`, `SfxRequest`, `SfxId`, `SfxInfo`, `SfxLoadReport`, `SfxConfig` | Consumer API and clamped config. `SfxRequest` and `SfxConfig` are final classes, not records, so options can be added compatibly |
| `codec` | `AudioFileDecoder`, `PcmNormalizer` | Detect the container by its bytes, decode, normalize. MP3 and Vorbis libraries are optional; without them only WAV loads. Opus is rejected |
| `dsp` | `FourierSfxCompiler`, `SfxInstrumentPalette`, `CompiledSfx` | Note-block compiler and the compiled form (parallel primitive arrays with per-tick offsets) |
| `dictionary` | `DictionarySfxCompiler`, `VanillaSoundDictionary`, `EsdxIndex`, `WaveBankStore`, `ClientSoundMirror`, `GameplaySignalFilter` | Match against the vanilla sound catalog |
| `runtime` | `PacketSfxDispatcher`, `SfxRegistry`, `CompiledSfxCache` | Loading, ownership, playback, disk cache |

### 7.3 Loading and ownership

- **Two entry points.** `eidos.sfx()` serves the shared folder (`plugins/Eidos/sfx/`, namespace `eidos:`, owner `ScopeId.RUNTIME`). `scope.sfx()` (`ScopeSfx`) loads under the plugin's namespace and is owned by that scope.
- **Threads.** Scanning, file reads and compilation run on `VIRTUAL`; at most `max-concurrent-compilations` (2) decode and compile at once behind a semaphore. Nothing runs on the main thread or on the plugin's own `scope.executor()`, so a slow decode cannot hold up a plugin's close.
- **Cancellation.** Every load holds an `SfxRegistry.LoadToken`. Publishing claims the id first and checks the token after, then undoes the claim if it was cancelled, the same rule scopes use for entities. Decode and analysis loops poll the token.
- **`reload()`** replaces all shared entries at once and cancels an earlier reload. **`loadNew()`** and the shared poller (2 s) compile only ids that are not registered, newest file first, publishing each as it finishes. The poller skips files younger than the debounce and files that failed and have not changed.
- **Scope close** stops the scope's playbacks and unregisters its sequences after its executor closed and before its entities are destroyed. Sounds already started on a client finish on their own.

### 7.4 Compilers

`PcmNormalizer` produces 24 kHz mono: it keeps the louder channel when left and right cancel out, removes DC below 20 Hz and resamples with a windowed sinc. Both compilers analyse 10 ms hops, five to a tick.

**`DictionarySfxCompiler`** is used when a dictionary for the exact server version loads. For each tick with enough unexplained energy it takes a 120 ms target segment and runs three passes:
1. Rank all eligible sounds by a pitch-independent descriptor and keep 64.
2. Solve the pitch for each and correlate spectrum and attack envelope; keep 18.
3. Pick voices greedily (non-negative matching pursuit on 64-band power), subtracting each voice's whole decay from the ticks after it and penalizing overshoot and tails beyond the end of the clip.

Never used: stereo sounds, and gameplay cues matched by `GameplaySignalFilter` (creeper, TNT, warden, wither, totem and similar). Sounds with a subtitle cost extra. `ClientSoundMirror` reproduces how the client resolves an event to a file, so each voice carries a seed that selects the intended variant. It also follows the volume rule of each version, which changed in 1.21.9 (`gainModel` in `cook-sfx/versions.properties`).

**`FourierSfxCompiler`** is the fallback and needs no assets. Three FFT branches share the hop grid: 512 points for attacks, 2,048 for 185–3,050 Hz, and 2,048 on audio decimated to 6 kHz for 44–185 Hz. It picks fundamentals by harmonic salience, subtracts their overtones, tracks voices so a held note is refreshed only after it has decayed, and maps the result to six tonal and three percussive note-block instruments.

### 7.5 Dictionary files

| File | Content | Where it lives |
|---|---|---|
| `vanilla.esdx` | Descriptors only, 404 bytes per sound. For 1.21.11: 1,746 events, 7,060 variants, 4,076 sounds, 2.1 MB. The original audio cannot be rebuilt from it | Built by `cook-sfx` into `cook-sfx/out/<version>/` (git-ignored) and packed into the matching NMS module |
| `*.eswb` + `.eswb.bits` | The original Ogg files (52 MB) and a bitmap of which are present | Server disk only, when `dictionary.fetch-vanilla-audio` is on. Never in the jar; the CI jar check fails on `.ogg` or `.eswb` |
| `*.esfx` | One compiled sequence, zlib-compressed with a CRC-32 | `plugins/Eidos/sfx/cache/compiled/` |

- **Building it:** `mvn -pl cook-sfx -am process-classes "-Dcook.sfx.skip=false"` (it builds the versions of the selected build line; add `"-Dcook.sfx.version=1.21.11"` for one version), then a normal full build. It uses assets from a local launcher or, with `-Dcook.sfx.fetch=true`, Mojang's servers. Asset indexes are pinned by SHA-1 in `cook-sfx/versions.properties`, sounds over 6 s, streamed sounds and music are left out, and repeated builds are byte-identical. A local jar includes only the versions built on that machine; CI and releases build the versions of each line through `.github/actions/prepare-sfx`, and the jar check fails if one is missing.
- **Loading it:** `VanillaSoundDictionary` opens on the first compilation, never in `onEnable`. A missing, unreadable or wrong-version index falls back to the note-block compiler.
- **Two quality levels:** without the wave bank (the default) pass 3 works from the stored descriptors; with it, from the decoded sounds. Measured on the 144-clip corpus: about 55 ms of compile time per second of audio without the bank and 750 ms with it, on a busy machine.
- **Compiled cache key:** source hash, compile options, dictionary hash and which recordings the compiler can use (`WaveBankStore.audioState()`), so turning on `fetch-vanilla-audio` compiles again. A sequence built while a download failed is played but not cached.
- **Memory:** decoded sounds (32 MB) and pitched analysis results (16 MB) are LRU caches cleared after 60 s idle. The bank is read through a `FileChannel`, never memory-mapped, so Windows can replace the file.

### 7.6 Playback

- One cursor advances all playbacks: `onTickEnd` hops to `ASYNC` on Paper, a 50 ms timer does it elsewhere. It follows the clock, so a playback more than two ticks behind skips to the current tick instead of bursting.
- **At most one bundle per viewer per tick**, across all playbacks; viewers with the same packets share one coalesced bundle.
- **Per viewer:** at most 8 voices per tick and about 64 estimated live voices, highest salience first. Congestion halves non-critical voices (yellow), leaves two (red) or none (critical). `CRITICAL` requests skip the congestion and live-voice limits but not the 8 per tick.
- **Global:** 128 active playbacks; a new one replaces a lower-priority one or is dropped. There is no limit on the total number of launches in a sequence.
- `dispense` plays at a point for viewers in range, `dispenseTo(players, request)` follows each player, and `dispenseTo` with coordinates plays at a fixed point. The returned count is the number of players the playback started for.
- A pitch shift that leaves the playable range picks another sound that reaches the note instead of clamping the pitch.
- `PacketSoundDispatcher` is not reused because its per-sound cooldown and token bucket would drop chord notes.

### 7.7 Known gaps

- **Held notes and glides** (violin, trumpet, charge-up) flutter or step. This is a limit of the client more than of the compiler.
- **Quality on the full catalog is moderate.** The compiler often layers several distant sounds where one close one exists. The better offline prototypes have not been ported.

---

## 8. Integration Instructions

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
Sounds do not join a frame; see section 5.

---

## 9. Known Limitations & Compatibility Constraints

- **Java 21+** is required (virtual threads, records, pattern matching); the 26.3 build requires Java 25+.
- **Mojang-mapped Paper/Leaf 1.21.4, 1.21.11 (with later hotfixes) and 26.3 (with patch releases)** have bridges; 1.21.5 – 1.21.10, 26.2 and 26.4 do not, and Eidos refuses to enable there (`paperweight-mappings-namespace: mojang` is set in `MANIFEST.MF`). Spigot-reobfuscated servers are not supported.
- **Folia**: not supported. `plugin.yml` does not declare `folia-supported`, and Eidos no longer detects the platform; `BukkitSyncDispatcher` and `PlayerSpatialIndex` use `Bukkit.getScheduler()` and `Bukkit.getOnlinePlayers()`, which regionized servers do not allow.
- **Client Protocol Gate**: Display entities require client protocol `>= 762` (1.19.4+), checked optionally via `ProtocolLib` when installed.

---

## 10. Component-Based Data Layer

`me.stella.eidos.data` establishes the foundational contracts (`ComponentKey`, `DataComponent`, `ComponentProvider`, `ComponentLookup`, `ComponentRegistry`, `ThreadPolicy`) without prematurely imposing a heavy ECS framework.

**Current status**: implemented is only registration. A plugin registers keys and providers through `EidosScope.register` / `registerProvider`, the registry rejects duplicate ids and types, releases a scope's registrations when it closes, and exposes a read-only `ComponentLookup`. Not implemented, and not called anywhere: `ComponentProvider.load` / `save`, `DataComponent.onAttach` / `onDetach`, and `ThreadPolicy` enforcement (the policy is stored on the key only). Nothing is persisted and no component instances are created or attached by Eidos. Public Javadoc and the README say so; do not describe the data layer as persistence.

Deferred, in order of intent:

1. `PlayerDataContainer` / `EntityDataContainer` with RAM-SSOT per-UUID locking (`CommitLocks`), `loadPolicy` (`CORE_LOGIN` vs `ON_DEMAND` vs `INDEX_ONLY`), and lifecycle hooks (`AsyncPlayerPreLoginEvent` / `PlayerQuitEvent`).
2. Pluggable storage backends:
   - AST-patching YAML store (preserving comments & unowned sections from Folle).
   - Binary/SQLite/SQL adapters via `ComponentProvider`.
   - Sliced background autosave & two-pass bounded emergency shutdown flush.
