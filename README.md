<div align="center">
  <br />
  <img src="public/logo.png" alt="Eidos Logo" width="160" />
  <h1>Eidos</h1>
  <p><strong>The shared toolkit behind <a href="https://github.com/LUCKYVN-NETWORK">LuckyVN</a>'s Paper and Leaf plugins</strong></p>

  <p>
    <a href="https://www.minecraft.net/"><img src="https://img.shields.io/badge/Minecraft-1.21.4%20%7C%201.21.11%2B-0284c7?style=for-the-badge&logo=minecraft&logoColor=white" alt="Minecraft 1.21.4 | 1.21.11+" /></a>
    <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-21%2B-6366f1?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" /></a>
    <a href="https://maven.apache.org/"><img src="https://img.shields.io/badge/Maven-3.9%2B-c71a36?style=for-the-badge&logo=maven&logoColor=white" alt="Maven 3.9+" /></a>
    <a href="https://papermc.io/"><img src="https://img.shields.io/badge/Platform-Paper%20%7C%20Leaf-16a34a?style=for-the-badge" alt="Platform Paper | Leaf" /></a>
  </p>

  <p>
    <a href="#architecture--highlights">Highlights</a> &nbsp;&bull;&nbsp;
    <a href="#build--verification">Build</a> &nbsp;&bull;&nbsp;
    <a href="#integration">Integration</a> &nbsp;&bull;&nbsp;
    <a href="#configuration">Configuration</a> &nbsp;&bull;&nbsp;
    <a href="#adding-a-server-version">Versions</a>
  </p>
</div>

> [!WARNING]
> **Eidos is still under heavy development.** APIs, configuration keys and defaults may change between versions without notice. Test each update on a staging server before deploying it to production.

---

**Eidos** is the common foundation for the plugins on the LuckyVN Minecraft network. Instead of every plugin building its own threading helpers, fake entities, sound throttling and version-specific code, they all share one well-tested library. Eidos runs as a standalone plugin that others depend on, or it can be bundled into a single plugin.

> [!IMPORTANT]
> **Requirements:** Java 21 or newer, and a Paper or Leaf server on Minecraft 1.21.4 or 1.21.11+. ProtocolLib is optional: when it is installed, Eidos only uses it to check that a client is new enough (1.19.4+) to see display entities.

---

## Architecture &amp; Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Work on the Right Thread</h3>
      <p>Choose where each piece of work runs: on the main server thread, on a shared worker pool, or on lightweight virtual threads. Multi-step jobs hop between them without ever blocking the server tick, and every player has an ordered queue, so their packets always arrive in sequence. On shutdown, pending work is cancelled cleanly instead of hanging.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129514; Entities Without the Entity Cost</h3>
      <p>Armor stands, display entities and dropped items that exist only as packets, so they never tick on the server. Players see them just like real entities: the same view distances, only in chunks their client has loaded, with smooth movement. Only what changed is sent, and updates stay in order even when several threads move the same entity.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128266; Sounds, Particles &amp; HUD</h3>
      <p>Sounds, particles, titles, action bars and boss bars are sent as packets and grouped together, so each player gets at most one bundle per tick from all systems combined. Sound spam is capped and spread out, distant sounds are the first to give way when things get busy, and critical sounds always get through.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#128246; Gentle on Connections</h3>
      <p>Eidos keeps an eye on how backed up each player's connection is. Large bursts are split into paced chunks, and when a player falls behind, cosmetic packets such as particles are dropped first, while entity spawns and removals never are. Keep-alives and combat packets keep flowing, so crowded scenes don't stall anyone's connection.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#129513; One API, Many Versions</h3>
      <p>Plugins are written against a single API that never changes with the Minecraft version. Everything that touches server internals lives in a small adapter per version, compiled against that version's server jar. At startup, Eidos picks the right adapter and checks it against the running server, refusing to start rather than failing later with a broken packet.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#128257; Safe With Many Plugins</h3>
      <p>Many plugins can share one Eidos. Each gets its own scope: when a plugin is disabled or reloaded, its tasks, entities and data components are cleaned up automatically, so nothing is left behind or leaks between reloads. A reload guard stops anyone from reloading Eidos itself while other plugins still depend on it.</p>
    </td>
  </tr>
</table>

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

This builds **`global/target/Eidos.jar`** and runs the offline test suite: over 300 tests, including stress tests and performance budgets. A further set replays entity packet ordering with real 1.21.4 packets; it needs the server's runtime libraries in the git-ignored `libs/nms/test-libs/` and is skipped without them (see [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md#real-packet-tests-nmsv1_21_4)).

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
# Eidos configuration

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
  # Maximum raw packets per ClientboundBundlePacket chunk (prevents Netty event-loop stalls)
  max-bundle-packets: 128
  # Token-bucket byte budget per viewer per 50ms tick (2x burst capacity)
  max-bytes-per-viewer-per-tick: 24576
  # Maximum COSMETIC packets (particles, ambient sounds) per viewer per 50ms tick
  max-cosmetic-packets-per-viewer-per-tick: 48
  # Maximum bundle chunks delivered immediately before virtual-thread pacing yields
  max-chunks-per-viewer-per-tick: 2
  # Yield delay (ms) between paced chunks on the viewer's virtual FIFO pipeline
  pacing-delay-millis: 25
  # Non-vanilla opt-in. false = congested viewers still receive every entity update (vanilla behaviour).
  # true = viewers with a backed-up connection skip some entity updates and are resynced once it drains.
  decimate-entity-updates: false

reload-guard:
  # Block plugin-manager reload/unload/disable/restart of Eidos while other plugins depend on it
  enabled: true
```

---

## Adding a Server Version

1. Create `nms/v1_21_X/` compiled against that version's server jar, implement the `nms/common` contract facets, and add a `PaperBridge21XX` extending `ComposedPlatformBridge` (see the port checklist in [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md)).
2. Add the module to `nms/pom.xml`, `pom.xml` (`<dependencyManagement>`), and `global/pom.xml`.
3. Register a new `AdapterDescriptor` entry in `PlatformBridgeLoader.DEFAULT_ADAPTERS`.

---

See [AGENTS.md](AGENTS.md) for contributor engineering rules, commit conventions, and base performance standards, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for internal architectural notes.
