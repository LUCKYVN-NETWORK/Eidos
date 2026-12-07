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
      <p><code>EidosExecutor</code> and <code>ResilientExecutionEngine</code> parameterize work by <code>ExecutionMode</code> (<code>SYNC</code>, <code>ASYNC</code>, <code>VIRTUAL</code>), isolating timer triggers from CPU pools and Java 21 virtual threads. Includes <code>ExecutionContext</code> ClassLoader propagation, explicit <code>transition(...)</code> hops, <code>assertMainThread(...)</code> guards, lock-free <code>AtomicSlot</code> CAS holders, and <code>SerialPipeline</code> per-viewer FIFO actors.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129514; Packet-Backed Virtual Entities</h3>
      <p><code>VirtualEntityManager</code> manages <code>VirtualArmorStandEntity</code>, <code>VirtualDisplayEntity</code> (Block/Item/Text), and <code>VirtualItemEntity</code> decoupled from Bukkit's entity lifecycle. Tracks viewers strictly by <code>UUID</code> (zero <code>Player</code> reference leaks), uses collision-free <code>Entity.ENTITY_COUNTER</code> IDs, enforces pinned + distance-sorted <code>client-view-limit</code> budgets, 1/4096 <code>RelativeMoveTracker</code> deltas, and dirty-flag coalescing.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128266; Bundled SFX &amp; Spatial Index</h3>
      <p><code>PlayerSpatialIndex</code> maintains a 500ms synchronized immutable snapshot with 16&times;16 chunk-grid buckets (<code>O(local)</code> queries). <code>PacketFrameCoordinator</code> coalesces multi-system packets into <code>ClientboundBundlePacket</code>s (up to <code>4096</code> packets). <code>PacketSoundDispatcher</code> adds 0.5-block quantization, 500/tick caps, soft culling, 50ms cooldowns, token-bucket throttling, and keyed sounds; <code>PacketParticleDispatcher</code> rides open frames automatically.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129513; Version Isolation &amp; Data Foundation</h3>
      <p><code>AbstractPaper21Bridge</code> factors shared 1.21.x Mojang-mapped NMS packet logic into <code>nms/common</code>, leaving thin version subclasses for JOML accessor and resource-key differences. <code>PlatformBridgeLoader</code> supports exact matches and newest-compatible fallback with startup probing. <code>me.stella.eidos.data</code> establishes <code>ComponentKey</code>, <code>DataComponent</code>, <code>ComponentProvider</code>, and <code>ComponentRegistry</code>.</p>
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
| `nms/common/` | `eidos-nms-common` | `AbstractPaper21Bridge` shared 1.21.x Mojang-mapped `PlatformBridge` implementation |
| `nms/v1_21_4/` | `eidos-nms-1.21.4` | `PaperBridge2104` (`Vector3f`/`Quaternionf`, `ResourceLocation`) |
| `nms/v1_21_8/` | `eidos-nms-1.21.8` | `PaperBridge2108` (`Vector3f`/`Quaternionf`, `ResourceLocation`) |
| `nms/v1_21_11/` | `eidos-nms-1.21.11` | `PaperBridge2111` (`Vector3fc`/`Quaternionfc`, `Identifier`) |
| `global/` | `Eidos` | Shades `core` + `nms/*` into `global/target/Eidos.jar` (`me.stella.Eidos`) |

<details>
<summary><strong>Core Package Tree (<code>me.stella.eidos</code>)</strong></summary>
<br />

```text
me.stella.eidos
├── api
│   ├── EidosConfig                         # Immutable runtime configuration & YAML loader
│   ├── EidosRuntime                        # Instance-owned runtime (standalone or embedded)
│   └── EidosService                        # Public service contract registered in ServicesManager
├── execution
│   ├── ExecutionMode                       # SYNC | ASYNC | VIRTUAL
│   ├── ExecutionContext                    # Caller owner & ContextClassLoader propagation
│   ├── EidosExecutor                       # Unified execution, scheduling & transition contract
│   ├── ResilientExecutionEngine            # 3-lane engine (timer / async pool / virtual threads)
│   ├── SyncDispatcher / BukkitSyncDispatcher # Main-thread dispatch abstraction & Bukkit impl
│   ├── TaskHandle / TaskMetrics            # Cancellation, status futures & live metrics
│   ├── AtomicSlot                          # Lock-free CAS reference holder
│   └── SerialPipeline                      # Lock-free MPSC per-viewer FIFO actor
├── platform
│   ├── PlatformBridge                      # Version-isolated opaque packet & connection contract
│   ├── PlatformVersion / PlatformBridgeLoader # Version parser & exact/compatible fallback loader
│   ├── PlayerSnapshot / PlayerSpatialIndex # 500ms chunk-bucketed immutable player snapshot
│   ├── PacketFrame / PacketFrameCoordinator # Tick-scoped ClientboundBundlePacket coalescing
│   ├── ClientProtocolGate                  # Optional ProtocolLib >= 762 Display entity check
│   └── BukkitLifecycleBridge               # Join/quit/world-change/respawn cleanup listener
├── runtime
│   ├── VirtualEntity / AbstractVirtualEntity # UUID-tracked virtual entity base & dirty coalescing
│   ├── VirtualArmorStandEntity             # Packet-backed ArmorStand (poses, equipment, passengers)
│   ├── VirtualDisplayEntity                # Packet-backed Block / Item / Text Display
│   ├── VirtualItemEntity                   # Packet-backed dropped item entity
│   ├── VirtualEntityManager                # Lifecycle, distance-sorted view budget & despawnAll
│   ├── VirtualEntityIdAllocator            # Shared collision-free Entity.ENTITY_COUNTER allocator
│   ├── RelativeMoveTracker                 # 1/4096 Pos/PosRot/Rot deltas with 200-move sync
│   └── EntityPosition / Transform / DisplayAppearance / TextAppearance / ArmorStandState
├── effects
│   ├── EffectDispatcher / EffectTarget     # Extensible Area & Players effect dispatch contracts
│   ├── SoundDispatcher / PacketSoundDispatcher # Quantized, capped, token-bucketed sound pipeline
│   ├── SoundRequest / SoundPriority        # Enum & namespaced-key sound requests
│   └── ParticleDispatcher / PacketParticleDispatcher / ParticleRequest / PositionedParticle
└── data
    ├── ComponentKey / ThreadPolicy         # Typed component IDs with MAIN_ONLY / CONCURRENT policy
    ├── DataComponent / ComponentProvider   # Component & async load/save SPI contracts
    └── ComponentRegistry                   # Thread-safe component & provider registry
```

</details>

---

## Build &amp; Verification

**Prerequisites:** JDK `21+`, Maven `3.9+`, and Mojang-mapped Paper/Leaf server JARs (`1.21.4`, `1.21.8`, `1.21.11`).

Place the server JARs in `libs/nms/` (see [libs/nms/README.md](libs/nms/README.md)) or extract them from Paperclip/Leaper bundles in `libs/dist-server/` via `cook-nms`:

```bash
# Skip cook-nms when prebuilt jars are already in libs/nms/
mvn -B -Dcook.skip=true clean test package
```

Optional properties:
- `-Dcook.skip=true` skips `cook-nms`; `-Dcook.force=true` forces re-extraction.
- `-Deidos.nms.1_21_4=...`, `-Deidos.nms.1_21_8=...`, `-Deidos.nms.1_21_11=...` override individual NMS server JAR paths.

The build produces **`global/target/Eidos.jar`** and runs **34 offline JUnit 5 tests** across 9 suites in `core/` covering execution lanes, `SerialPipeline` ordering, chunk-bucketed spatial queries, version fallback resolution, `PacketFrameCoordinator` coalescing, virtual entity culling/cleanup, sound throttling, multi-plugin runtime integration, connection-quality backpressure/pacing, and baseline performance/stress benchmarks.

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
// 1. Configurable execution & explicit thread transition
eidos.executor().transition(
        eidos.executor().supply(ExecutionMode.VIRTUAL, () -> computeExpensiveState()),
        ExecutionMode.SYNC,
        state -> applyToBukkitWorld(state)
);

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

## Configuration

Default [config.yml](global/src/main/resources/config.yml):

```yaml
execution:
  # 0 = auto-size from available CPU cores (clamped between 4 and 32)
  async-threads: 0
  # Execution mode for virtual entity dirty flushes: SYNC, ASYNC, or VIRTUAL
  entity-mode: VIRTUAL
  # Execution mode for packet sound/particle dispatch: SYNC, ASYNC, or VIRTUAL
  effect-mode: VIRTUAL

spatial-index:
  # How often online player coordinates are snapshotted on the main thread (ms)
  snapshot-period-millis: 500

virtual-entities:
  # Maximum non-pinned virtual entities rendered simultaneously per viewer
  client-view-limit: 50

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
```

---

## Adding a Server Version

1. Create `nms/v1_21_X/` with a `PaperBridge21XX` class extending `AbstractPaper21Bridge` (implementing only the JOML `DataValue` and keyed-sound hooks).
2. Add the module to `nms/pom.xml`, `pom.xml` (`<dependencyManagement>`), and `global/pom.xml`.
3. Register a new `AdapterDescriptor` entry in `PlatformBridgeLoader.DEFAULT_ADAPTERS`.

---

See [AGENTS.md](AGENTS.md) for contributor engineering rules, commit conventions, and base performance standards, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for internal architectural notes.
