# Troubleshooting & FAQ

## Common Issues

### 1. `IllegalStateException` when calling `eidos.scope(this)` in `onDisable()`
* **Why:** Eidos closes your plugin's scope on `PluginDisableEvent`, which fires *before* Bukkit calls your `onDisable()`. Asking for a scope for a disabled plugin instance throws `IllegalStateException`.
* **Fix:** Call `eidos.scope(this)` once in `onEnable()`, keep the `EidosScope` in a field, and register any Eidos-related teardown inside `scope.onClose(() -> ...)`.

### 2. My virtual entity was created, but players don't see it
Check these in order:
1. Did you call `entity.addViewer(player.getUniqueId())`? Virtual entities start with zero viewers.
2. Is `entity.isVisible()` `true` and not locked hidden (`lockVisibility()`)?
3. Is the player in the same world, online, and has that chunk loaded on their client?
4. Is the player within `virtual-entities.render-range` (or `entity.renderRange()`) and not blocked by `virtual-entities.client-view-limit`?
5. If it is a display entity (`TEXT_DISPLAY`, `BLOCK_DISPLAY`, `ITEM_DISPLAY`), is the player's client `1.19.4` or newer?
6. Is the player blacklisted via `entity.setViewerBlacklisted(...)` or `eidos.setGlobalViewerBlacklisted(...)`?

### 3. My particles don't appear far away, or players with "Minimal" particles can't see them
* **Why:** By default, Eidos matches vanilla gameplay particles (`overrideLimiter = false`, `alwaysShow = false`).
* **Fix:** Opt in on the `ParticleRequest`:

```java
ParticleRequest.of(Particle.END_ROD, 1).forced().alwaysShown()
```

### 4. `IllegalStateException` from `setText`, `setBlock`, or `setItem`
* **Why:** `VirtualDisplayEntity` checks the display's type. Calling `setText(...)` on a `BLOCK_DISPLAY` or `setBlock(...)` on an `ITEM_DISPLAY` throws `IllegalStateException`.
* **Fix:** Only call `setText`/`setTextAppearance` on text displays, `setBlock` on block displays, and `setItem` on item displays.

### 5. `setTeleportDuration(100)` only glides for 59 ticks
* **Why:** The vanilla Minecraft client caps teleport interpolation at `59` ticks, so Eidos clamps `setTeleportDuration(...)` to `0..59`.

### 6. My code hangs or never sends inside `try (PacketFrame frame = ...)`
* **Why:** Either the frame was opened without closing on the same thread, or your code called `.get()` / `.join()` on `eidos.particles().dispenseTo(...)` *inside* the `try` block (a particle future from inside an open frame only completes after the frame closes).
* **Fix:** Always use `try (PacketFrame frame = eidos.openPacketFrame())`, never wait on particle futures inside the block, and remember that sounds never join a frame.

### 7. Reloading with PlugMan fails or breaks the plugin
* **Why:** Paper cannot re-enable a plugin after `/plugman disable` + `enable` or `/plugman restart`, and Eidos's reload guard blocks reloading Eidos itself while other plugins depend on it.
* **Fix:** Use `/plugman reload <YourPlugin>` for dependent plugins, and restart the server whenever you update `Eidos.jar`.

### 8. Offline unit tests fail with `IllegalStateException: No RegistryAccess implementation found`
* **Why:** In Paper 1.21+, touching `org.bukkit.Sound` constants or constructing `new ItemStack(Material.*)` without a booted Paper server throws this error.
* **Fix:** In offline JVM tests, use `SoundRequest.ofKey("minecraft:...", 1.0f, 1.0f)` instead of `Sound.*`, and stub `ItemStack` instances where needed.

### 9. Invalid `blockData`, unloaded worlds, or empty/null targets
* **Block displays:** Passing a malformed `blockData` string falls back safely during packet construction rather than throwing or crashing client connections.
* **Sounds & particles:** Unloaded worlds, offline players, `null` entries inside a `Collection`, and non-positive or `NaN` ranges are skipped silently (completing `dispenseTo` futures with `0` after shutdown).

---

## Frequently Asked Questions

**Does Eidos save or load `DataComponent` data for me?**
No. Right now Eidos only stores registered `ComponentKey` and `ComponentProvider` definitions under your scope and lets other plugins look them up via `eidos.components()`. Persistence, instantiation, `onAttach`/`onDetach`, and `ThreadPolicy` enforcement are not handled by Eidos.

**Does `dispenseTo` guarantee the player received the sound or particle?**
The returned `CompletableFuture<Integer>` tells you how many online, matching players were handed to Eidos's connection shaper. Under heavy connection congestion, decorative packets (particles and `AMBIENT` sounds) can still be dropped before reaching the network.

**Can Eidos send titles, action bars, or boss bars?**
Eidos does not currently expose a consumer API for titles, action bars, or boss bars. Use Paper's Adventure API (`player.showTitle`, `player.sendActionBar`, `player.showBossBar`) directly on your plugin side.

**Does Eidos support Folia?**
No. Eidos targets Paper and Leaf `1.21.4` and `1.21.11+` and assumes a single main server thread for `ExecutionMode.SYNC`.
