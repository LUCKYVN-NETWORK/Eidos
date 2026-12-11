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
    <img src="https://img.shields.io/badge/Status-Alpha-f97316?style=for-the-badge" alt="Status: Alpha" />
  </p>

  <p>
    <a href="#architecture--highlights">Highlights</a> &nbsp;&bull;&nbsp;
    <a href="#building">Build</a> &nbsp;&bull;&nbsp;
    <a href="#using-eidos-in-a-plugin">Usage</a> &nbsp;&bull;&nbsp;
    <a href="#configuration">Configuration</a> &nbsp;&bull;&nbsp;
    <a href="#contributing">Contributing</a>
  </p>
</div>

> [!WARNING]
> **Eidos is in alpha and still under heavy development.** APIs, configuration keys and defaults may change between versions without notice. Test each update on a staging server before deploying it to production.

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
      <h3>&#128266; Sounds &amp; Particles</h3>
      <p>Sounds and particles are sent as packets from any thread. Particles sent together with entity updates can share one bundle per player, so a busy scene costs each connection a single send. Sound spam is capped and spread out: distant and ambient sounds are the first to give way when things get busy, and critical sounds always get through.</p>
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
      <p>Many plugins can share one Eidos. Each gets its own scope: when a plugin is disabled or reloaded, its tasks, entities and registered components are cleaned up automatically, before the plugin's own shutdown code runs, so nothing is left behind between reloads. A reload guard stops anyone from reloading Eidos itself while other plugins still depend on it.</p>
    </td>
  </tr>
</table>

---

## Building

You need JDK 21+, Maven 3.9+, and the Mojang-mapped Paper/Leaf server jars for 1.21.4 and 1.21.11 in `libs/nms/` (see [libs/nms/README.md](libs/nms/README.md); `cook-nms` can extract them from Paperclip/Leaper bundles placed in `libs/dist-server/`).

```bash
mvn -B -Dcook.skip=true clean test package
```

This runs the test suite and produces the plugin at **`global/target/Eidos.jar`**. Drop `-Dcook.skip=true` to extract the server jars first, and pass `-Deidos.nms.1_21_4=...` or `-Deidos.nms.1_21_11=...` to use jars stored elsewhere.

---

## Using Eidos in a Plugin

### As a shared plugin (recommended)

1. Install `Eidos.jar` on the server and add `depend: [Eidos]` to your `plugin.yml`.
2. Add `me.stella:eidos-core:2026.49.0` to your build with `<scope>provided</scope>`.
3. Get the shared service and open a scope for your plugin in `onEnable`:

```java
EidosService eidos = Bukkit.getServicesManager().load(EidosService.class);
EidosScope scope = eidos.scope(this);
```

Create everything through the scope. What it owns is cleaned up automatically when your plugin is disabled or reloaded, so you don't need any Eidos teardown in `onDisable`. Keep your own cleanup in `onClose` hooks: the scope closes before `onDisable` runs, and asking for it again from `onDisable` fails.

```java
scope.executor().scheduleAtFixedRate(                      // repeating tasks
        ExecutionMode.VIRTUAL, Duration.ZERO, Duration.ofSeconds(1), this::refresh);

VirtualDisplayEntity label = scope.entities().createTextDisplay( // virtual entities
        EntityPosition.of(worldId, x, y, z), TextAppearance.of(Component.text("Hello")));
label.addViewer(player.getUniqueId());                     // nobody sees it until you add viewers

scope.register(MY_KEY);                                    // component definitions (not persisted by Eidos)
scope.onClose(() -> myCache.clear());                      // anything else
```

### Embedded in a single plugin

Shade `eidos-core` and the `eidos-nms-*` modules into your plugin and run your own runtime:

```java
EidosRuntime runtime = EidosRuntime.builder(this)
        .config(EidosConfig.defaults())
        .build();
runtime.start();

// In onDisable():
runtime.shutdown();
```

### Examples

```java
// Do the heavy part off the main thread, then apply the result on it
LaneFlow<Void, Void> refresh = LaneFlow
        .supply(ExecutionMode.SYNC, () -> captureBukkitState())
        .thenApply(ExecutionMode.VIRTUAL, state -> computeExpensiveState(state))
        .thenAccept(ExecutionMode.SYNC, result -> applyToBukkitWorld(result));
scope.executor().start(refresh);

// Send an entity move and a particle burst to each player in one bundle
try (PacketFrame frame = eidos.openPacketFrame()) {
    label.setPosition(nextPosition);
    eidos.particles().dispense(worldId, x, y, z, ParticleRequest.of(Particle.END_ROD, 5), 24.0);
}

// Play a sound to the players within 24 blocks (sounds are sent on their own schedule, not in the frame)
eidos.sounds().dispense(
        worldId, x, y, z,
        SoundRequest.ofKey("minecraft:entity.experience_orb.pickup", 1.0f, 1.2f)
                .withCategory(SoundCategory.PLAYERS),
        24.0
);

// Hand an entity to another plugin
scope.entities().transfer(label, eidos.scope(otherPlugin));
```

### Reloading

- Plugins that use a scope can be reloaded with `/plugman reload <Plugin>`.
- Don't use `/plugman disable` + `enable` or `/plugman restart` on any plugin: Paper cannot re-enable a disabled plugin.
- To update Eidos itself while other plugins depend on it, restart the server. The reload guard blocks reloading Eidos in that case (`reload-guard.enabled`).

---

## Configuration

The settings most servers change, from [config.yml](global/src/main/resources/config.yml) (each one is described there in more detail):

| Setting | Default | What it does |
|---|---|---|
| `virtual-entities.render-range` | `vanilla` | How far away entities are shown. `vanilla` uses each entity type's tracking range from `spigot.yml`; a number sets a fixed distance in blocks; `0` shows them at any distance. |
| `virtual-entities.client-view-limit` | `0` | Maximum entities shown to one player, nearest first. `0` means no limit, like vanilla. |
| `spatial-index.snapshot-period-millis` | `100` | How often player positions are refreshed, in milliseconds. |
| `execution.async-threads` | `0` | Size of the worker pool. `0` picks it from the number of CPU cores; a number is kept between 2 and 32. |
| `execution.effect-mode` | `VIRTUAL` | Which threads build and send sounds and particles: `SYNC`, `ASYNC` or `VIRTUAL`. |
| `effects.sound.max-per-tick` | `500` | Most sounds sent per 50 ms across the server; quieter ones are dropped first beyond it. |
| `network.max-bytes-per-viewer-per-tick` | `24576` | Bandwidth budget per player per tick, in bytes. |
| `network.max-cosmetic-packets-per-viewer-per-tick` | `48` | Most particle and ambient-sound packets one player receives per tick. |
| `network.max-bundle-packets` | `128` | Largest number of packets in one bundle; bigger bursts are split and paced. |
| `network.decimate-entity-updates` | `false` | When `true`, players with a slow connection skip some entity updates and catch up afterwards. |
| `reload-guard.enabled` | `true` | Blocks reloading Eidos while other plugins depend on it. |

> [!NOTE]
> An existing `config.yml` is never overwritten on update. `execution.entity-mode` and the remaining `network` pacing keys are listed in the file; `entity-mode` has no effect. Servers set up before the current defaults should check `client-view-limit` and `snapshot-period-millis` by hand.

---

## Contributing

Read [AGENTS.md](AGENTS.md) for the engineering rules and commit conventions. Supporting a new server version means adding a small adapter module; [docs/NMS_LAYERING.md](docs/NMS_LAYERING.md) walks through it, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) has the internal design notes.
