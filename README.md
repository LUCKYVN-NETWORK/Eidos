<div align="center">
  <br />
  <img src="public/logo.png" alt="Eidos Logo" width="160" />
  <h1>Eidos</h1>
  <p><strong>Shared Java infrastructure library for execution, virtual entities, packet SFX, and version-isolated NMS — engineered for <a href="https://github.com/LUCKYVN-NETWORK">LuckyVN</a> on Java 21+</strong></p>

  <p>
    <a href="https://www.minecraft.net/"><img src="https://img.shields.io/badge/Minecraft-1.21.4%20%E2%80%93%201.21.11-0284c7?style=for-the-badge&logo=minecraft&logoColor=white" alt="Minecraft 1.21.4 – 1.21.11" /></a>
    <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-21%2B-6366f1?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" /></a>
    <a href="https://maven.apache.org/"><img src="https://img.shields.io/badge/Maven-3.9%2B-c71a36?style=for-the-badge&logo=maven&logoColor=white" alt="Maven 3.9+" /></a>
    <a href="https://papermc.io/"><img src="https://img.shields.io/badge/Platform-Paper%20%7C%20Leaf-16a34a?style=for-the-badge" alt="Platform Paper | Leaf" /></a>
  </p>

  <p>
    <a href="#architecture--highlights">Highlights</a> &nbsp;&bull;&nbsp;
    <a href="#layout">Layout</a> &nbsp;&bull;&nbsp;
    <a href="#build--verification">Build</a> &nbsp;&bull;&nbsp;
    <a href="#integration">Integration</a> &nbsp;&bull;&nbsp;
    <a href="#configuration">Configuration</a> &nbsp;&bull;&nbsp;
    <a href="#adding-a-server-version">Versions</a>
  </p>
</div>

---

**Eidos** is the foundational Java infrastructure library and Paper/Leaf plugin for the LuckyVN Minecraft network. It consolidates commonly reimplemented systems across server cores — configurable sync/async/virtual-thread execution, packet-backed virtual entities, chunk-bucketed spatial indexing, bundled sound/particle distribution, and component data contracts — behind a version-independent API (`eidos-core`) isolated from per-version Mojang-mapped NMS bridges (`nms/v1_21_*`).

> [!IMPORTANT]
> **Java 21+, Mojang Mappings &amp; Optional ProtocolLib:** Eidos targets `--release 21`, uses Java 21 virtual threads, and declares `paperweight-mappings-namespace: mojang` in `MANIFEST.MF`. `ProtocolLib` is strictly `softdepend` and is queried **only** via reflection in `ClientProtocolGate` to check client Display entity support (`protocolVersion >= 762`, Minecraft `1.19.4+`).

---

## Architecture &amp; Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Configurable 3-Lane Execution</h3>
      <p><code>EidosExecutor</code> and <code>ResilientExecutionEngine</code> parameterize work by <code>ExecutionMode</code> (<code>SYNC</code>, <code>ASYNC</code>, <code>VIRTUAL</code>), isolating timer triggers from CPU pools and Java 21 virtual threads. Includes <code>ExecutionContext</code> ClassLoader propagation, typed reusable <code>LaneFlow</code> lane chains and one-off <code>switchLane(...)</code> hops, <code>assertMainThread(...)</code> guards, lock-free <code>AtomicSlot</code> CAS holders, and <code>SerialPipeline</code> per-viewer FIFO actors.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129514; Packet-Backed Virtual Entities</h3>
      <p><code>VirtualEntityManager</code> manages <code>VirtualArmorStandEntity</code>, <code>VirtualDisplayEntity</code> (Block/Item/Text), and <code>VirtualItemEntity</code> decoupled from Bukkit's entity lifecycle. Tracks viewers strictly by <code>UUID</code> (zero <code>Player</code> reference leaks), uses collision-free <code>Entity.ENTITY_COUNTER</code> IDs, shows each entity to the viewers within the vanilla tracking range of its type (<code>render-range</code>, limited by the send view distance of each viewer) whose client holds the chunk the entity is in, with an optional pinned + distance-sorted <code>client-view-limit</code> cap (off by default), 1/4096 <code>RelativeMoveTracker</code> deltas, and dirty-flag coalescing.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128266; Bundled SFX &amp; Spatial Index</h3>
      <p><code>PlayerSpatialIndex</code> maintains a 500ms synchronized immutable snapshot with 16&times;16 chunk-grid buckets (<code>O(local)</code> queries). <code>PacketFrameCoordinator</code> coalesces multi-system packets into <code>ClientboundBundlePacket</code>s (up to <code>4096</code> packets). <code>PacketSoundDispatcher</code> adds 0.5-block quantization, 500/tick caps, soft culling, 50ms cooldowns, token-bucket throttling, and keyed sounds; <code>PacketParticleDispatcher</code> rides open frames automatically.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129513; Version Isolation &amp; Data Foundation</h3>
      <p><code>nms/common</code> holds version-neutral packet facets and sequencing (<code>ComposedPlatformBridge</code>) and compiles without a server jar; each version module implements the facets against its own Mojang-mapped server jar, so signature drift fails at compile time. <code>PlatformBridgeLoader</code> supports exact matches and newest-compatible fallback with startup probing. <code>me.stella.eidos.data</code> establishes <code>ComponentKey</code>, <code>DataComponent</code>, <code>ComponentProvider</code>, and <code>ComponentRegistry</code>.</p>
    </td>
  </tr>
</table>

---

## Layout

| Module | Artifact | Contents |
|---|---|---|
| `/` | `eidos-parent` | Parent / aggregator POM (`Java 21`, `enforcer`, shared dependency management) |
| `cook-nms/` | `eidos-cook-nms` | Optional Paperclip/Leaper Mojang-mapped server JAR extractor (`Cook.java`) |
| `core/` | `eidos-core` | Version-independent engine, execution, spatial index, virtual entities, SFX, data contracts, and `EidosService` |
| `nms/common/` | `eidos-nms-common` | Version-neutral facet contract, packet composers, and `ComposedPlatformBridge` (no NMS) |
| `nms/v1_21_4/` | `eidos-nms-1.21.4` | `PaperBridge2104` (`Vector3f`/`Quaternionf`, `ResourceLocation`, `parseOptional`) |
| `nms/v1_21_11/` | `eidos-nms-1.21.11` | `PaperBridge2111` (`Vector3fc`/`Quaternionfc`, `Identifier`, `MAP_CODEC`) |
| `global/` | `Eidos` | Shades `core` + `nms/*` into `global/target/Eidos.jar` (`me.stella.Eidos`) |

<details>
<summary><strong>Core Package Tree (<code>me.stella.eidos</code>)</strong></summary>
<br />

```text
me.stella.eidos
├── api
│   └── EidosConfig / EidosRuntime / EidosService
├── execution
│   ├── contract                            # ExecutionMode, ExecutionContext, EidosExecutor, TaskHandle, SyncDispatcher
│   ├── engine                              # ResilientExecutionEngine, BukkitSyncDispatcher
│   ├── flow                                # LaneFlow typed lane chains
│   └── primitive                           # AtomicSlot, SerialPipeline
├── platform
│   ├── bridge                              # PlatformBridge, HudPacketBridge, WorldPacketBridge, ItemNbtBridge, Loader
│   ├── network                             # PacketPriority, TrafficShaperConfig, ConnectionTrafficShaper, PacketFrame*
│   ├── spatial                             # PlayerSnapshot, PlayerSpatialIndex
│   └── lifecycle                           # BukkitLifecycleBridge
├── runtime
│   ├── entity                              # VirtualEntity, AbstractVirtualEntity, Virtual{ArmorStand,Display,Item}Entity
│   ├── model                               # EntityPosition, Transform, DisplayAppearance, TextAppearance, ArmorStandState
│   └── tracking                            # VirtualEntityManager, VirtualEntityIdAllocator, RelativeMoveTracker
├── effects
│   ├── contract                            # EffectDispatcher, EffectTarget
│   ├── sound                               # SoundDispatcher, PacketSoundDispatcher, SoundRequest, SoundPriority
│   ├── particle                            # ParticleDispatcher, PacketParticleDispatcher, ParticleRequest
│   └── hud                                 # BossBarPatch
└── data
    ├── contract                            # ComponentKey, DataComponent, ComponentProvider, ThreadPolicy
    └── registry                            # ComponentRegistry
```

</details>

---

## Build &amp; Verification

**Prerequisites:** JDK `21+`, Maven `3.9+`, and Mojang-mapped Paper/Leaf server JARs (`1.21.4`, `1.21.11`).

Place the server JARs in `libs/nms/` (see [libs/nms/README.md](libs/nms/README.md)) or extract them from Paperclip/Leaper bundles in `libs/dist-server/` via `cook-nms`:

```bash
# Skip cook-nms when prebuilt jars are already in libs/nms/
mvn -B -Dcook.skip=true clean test package
```

Optional properties:
- `-Dcook.skip=true` skips `cook-nms`; `-Dcook.force=true` forces re-extraction.
- `-Deidos.nms.1_21_4=...`, `-Deidos.nms.1_21_11=...` override individual NMS server JAR paths.

The build produces **`global/target/Eidos.jar`** and runs over **200 offline JUnit 5 tests** in `core/` covering execution lanes, `LaneFlow` chaining and shutdown, `SerialPipeline` ordering, chunk-bucketed spatial queries, version resolution and fallback, `PacketFrameCoordinator` coalescing, virtual entity culling/cleanup, sound throttling, multi-plugin runtime integration, connection-quality backpressure/pacing, package-structure rules, and baseline performance/stress benchmarks.

---

## Integration

### Mode A: Standalone Shared Plugin (Recommended)

1. Add `depend: [Eidos]` to your plugin's `plugin.yml`.
2. Depend on `me.stella:eidos-core:2026.49.0` with `<scope>provided</scope>`.
3. Retrieve the shared `EidosService` from Bukkit's `ServicesManager` (or `Eidos.service()`):

```java
EidosService eidos = Bukkit.getServicesManager().load(EidosService.class);
```

### Mode B: Embedded Shaded Library

Shade `eidos-core` and `eidos-nms-*` into your plugin and manage an `EidosRuntime` tied to your plugin lifecycle:

```java
EidosRuntime runtime = EidosRuntime.builder(this)
        .config(EidosConfig.defaults())
        .build();
runtime.start();

// In onDisable():
runtime.shutdown();
```

### Usage Snippets

```java
// 1. Explicit lane hops: build a chain once, start it many times
LaneFlow<Void, Void> refresh = LaneFlow
        .supply(ExecutionMode.SYNC, () -> captureBukkitState())
        .thenApply(ExecutionMode.VIRTUAL, state -> computeExpensiveState(state))
        .thenAccept(ExecutionMode.SYNC, result -> applyToBukkitWorld(result));
eidos.executor().start(refresh);

// ...or a single hop
eidos.executor().switchLane(loadFuture, ExecutionMode.SYNC, data -> applyToBukkitWorld(data));

// 2. Coalesced virtual entity + particle frame
try (PacketFrame frame = eidos.openPacketFrame()) {
    display.setPosition(nextPosition);
    eidos.particles().dispenseBatch(worldId, x, y, z, particles, 32.0);
}

// 3. Spatial & keyed packet sounds
eidos.sounds().dispense(
        worldId, x, y, z,
        SoundRequest.ofKey("minecraft:entity.experience_orb.pickup", SoundCategory.PLAYERS, 1.0f, 1.2f, SoundPriority.IMPORTANT),
        24.0
);
```

---

## Reloads and cleanup

Paper disables a plugin in this order: `PluginDisableEvent`, the plugin's `onDisable`, then its class loader closes and its tasks and listeners are removed. Code still running after `onDisable` returns fails with "zip file closed". Plugin-manager `reload` unloads and loads a plugin with a fresh class loader and does not reload its dependents. `/plugman disable` followed by `/plugman enable`, and `/plugman restart`, never work on Paper: a disabled plugin cannot be re-enabled from its closed jar.

A plugin built on the shared Eidos should take one `EidosScope` in `onEnable` and route its Eidos work through it:

```java
public final class MyPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        EidosService eidos = Bukkit.getServicesManager().load(EidosService.class);
        EidosScope scope = eidos.scope(this);

        scope.register(MY_KEY);                              // components are unregistered at close
        scope.executor().scheduleAtFixedRate(                // tasks are cancelled at close
                ExecutionMode.VIRTUAL, Duration.ZERO, Duration.ofSeconds(1), this::refresh);
        scope.track(display);                                // entities (e.g. a VirtualDisplayEntity) despawn at close
        scope.onClose(() -> myCache.clear());                // any other Eidos-related teardown
    }
}
```

The scope closes by itself on the plugin's `PluginDisableEvent`, before `onDisable` runs and while the plugin's classes still load:

1. `onClose` hooks run, last registered first; a failing hook is logged and the others still run.
2. The scope's executor closes: delayed and periodic tasks are cancelled, queued tasks that have not started are skipped (their statuses fail with `RejectedExecutionException`), and running tasks are awaited for up to 2 s.
3. Tracked entities despawn, with one batched remove packet per viewer.
4. The scope's components are unregistered, so the reloaded plugin can register the same ids again.

During `onDisable` the scope already refuses new work. `scope.close()` may be called manually and is idempotent; a later `eidos.scope(plugin)` returns a fresh scope. When Eidos itself shuts down, every open scope closes first.

Rules:

- Reloading a plugin that uses a scope with `/plugman reload <Plugin>` is supported.
- Reloading Eidos is only safe when nothing depends on it. The reload guard cancels `/plugman reload|unload|disable Eidos` and `/plugman reload all|*` while dependents are enabled (plugins declaring Eidos in `depend` / `softdepend`, plus plugins with an open scope), and always cancels `/plugman restart Eidos`. Toggle it with `reload-guard.enabled` (default `true`).
- To update Eidos while dependents exist, restart the server.

---

## Configuration

Default [config.yml](global/src/main/resources/config.yml):

```yaml
execution:
  # 0 = auto-size from available CPU cores (clamped between 4 and 32)
  async-threads: 0
  # No effect on virtual entities: position and metadata changes are flushed by the shared
  # async drain (one bundle per viewer; at the end of the tick for changes made on the main
  # thread, otherwise at most once per 50 ms) in every mode. Kept so existing
  # configs and EidosConfig.defaultEntityExecutionMode() keep loading.
  entity-mode: VIRTUAL
  # Execution mode for packet sound/particle dispatch: SYNC, ASYNC, or VIRTUAL
  effect-mode: VIRTUAL

spatial-index:
  # How often online player coordinates are snapshotted on the main thread (ms); viewers are ranked again
  # when the snapshot shows they moved 2 blocks since their last ranking
  snapshot-period-millis: 100

virtual-entities:
  # Maximum non-pinned virtual entities rendered simultaneously per viewer, nearest first.
  # 0 = no cap (default): every entity in range is shown, like vanilla tracking.
  # NON-VANILLA when set above 0: the cap hides entities that are in range and in a sent chunk.
  client-view-limit: 0
  # Horizontal distance (blocks) beyond which a virtual entity is not sent to a viewer; pinned entities ignore it.
  # vanilla (default; "auto" from older configs means the same) = the tracking range of the entity's type from
  #   spigot.yml (armor stand: other 64, item: misc 96, displays: display 128 unless spigot.yml says otherwise),
  #   at most the viewer's send view distance x 16, as vanilla does.
  # a number = that many blocks for every entity (NON-VANILLA: not limited by the send view distance),
  # 0 = unlimited (NON-VANILLA).
  render-range: vanilla

effects:
  sound:
    # Global safety cap of aggregated sounds dispatched per 50ms flush tick
    max-per-tick: 500

network:
  # Maximum raw packets per ClientboundBundlePacket chunk
  max-bundle-packets: 128
  # Token-bucket byte budget per viewer per 50ms tick (2x burst capacity)
  max-bytes-per-viewer-per-tick: 24576
  # Maximum COSMETIC packets (particles, ambient sounds) per viewer per 50ms tick
  max-cosmetic-packets-per-viewer-tick: 48
  # Maximum bundle chunks delivered immediately before virtual-thread pacing yields
  max-chunks-per-viewer-per-tick: 2
  # Yield delay (ms) between paced chunks on the viewer's virtual FIFO pipeline
  pacing-delay-millis: 25
  # Non-vanilla opt-in. false = congested viewers still receive every entity update (vanilla behaviour).
  # true = viewers with a backed-up connection skip some entity updates and are resynced once it drains.
  decimate-entity-updates: false
```

---

## Adding a Server Version

1. Create `nms/v1_21_X/` compiled against that version's server jar, implement the `nms/common` contract facets, and add a `PaperBridge21XX` extending `ComposedPlatformBridge` (see the port checklist in [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md)).
2. Add the module to `nms/pom.xml`, `pom.xml` (`<dependencyManagement>`), and `global/pom.xml`.
3. Register a new `AdapterDescriptor` entry in `PlatformBridgeLoader.DEFAULT_ADAPTERS`.

---

See [AGENTS.md](AGENTS.md) for contributor engineering rules, commit conventions, and base performance standards, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for internal architectural notes.
