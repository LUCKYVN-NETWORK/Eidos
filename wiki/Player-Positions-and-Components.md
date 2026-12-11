# Player Positions & Components

This page covers two shared tools on `EidosService`:
1. **`eidos.players()`** — fast, thread-safe lookup of where online players are.
2. **`eidos.components()`** — a shared registry for component keys and providers.

---

## Looking Up Player Positions (`eidos.players()`)

Normally, reading `player.getLocation()` or scanning `world.getPlayers()` must happen on the main server thread. `eidos.players()` solves this by publishing an immutable snapshot of online players so you can query it from **any thread** without touching Bukkit.

```java
// Get one player's last known position (returns null if offline)
PlayerSnapshot snap = eidos.players().point(playerId);
if (snap != null) {
    EntityPosition aboveHead = snap.toPosition().offset(0, 2.2, 0);
}

// Find all players within 24 blocks of a point (straight-line 3D distance)
List<UUID> nearbyPlayers = eidos.players().nearby(worldId, 10.0, 64.0, 10.0, 24.0);

// Count online players in the current snapshot
int online = eidos.players().size();
```

### How fresh is the snapshot?
* By default, Eidos refreshes the snapshot every **100 ms** (`spatial-index.snapshot-period-millis` in `config.yml`, minimum 50 ms), as well as on player teleports and world changes.
* Because of that refresh window, a player who *just* joined, left, or moved within the last ~100 ms may not be reflected yet. For exact same-tick combat checks, use Bukkit on the `SYNC` lane; for effects, holograms, and nearby queries, `eidos.players()` is ideal.

---

## Component Registry (`scope.register` & `eidos.components()`)

Eidos lets plugins register `ComponentKey` definitions and `ComponentProvider` instances inside their [scope](Scopes-and-Reloading), and lets other plugins look them up through `eidos.components()`:

```java
// Register under your scope (automatically unregistered when your plugin disables/reloads)
scope.register(MY_KEY);
scope.registerProvider(myProvider);

// Look up from anywhere via EidosService
Optional<ComponentKey<?>> found = eidos.components().findById(MY_KEY.id());
Optional<ComponentProvider<MyData>> provider = eidos.components().providerFor(MY_KEY);
```

> [!IMPORTANT]
> **Current scope of the data layer:** Eidos **only registers** keys and providers and lets you look them up. It does **not** load, save, persist, or instantiate `DataComponent` objects, does **not** call `DataComponent.onAttach()` / `onDetach()`, and does **not** enforce `ThreadPolicy`. Your plugin remains responsible for loading and saving its own data.

---

## Going Deeper

* `PlayerLocator.nearby(...)` uses 16x16 chunk buckets under the hood, so queries stay fast even with hundreds of online players while returning the exact same matches as a brute-force distance check.
* Passing a negative radius to `nearby(...)` returns an empty list rather than throwing an exception.
* After Eidos shuts down, `eidos.players()` returns empty results (`size() == 0`, `point(...) == null`, `nearby(...)` empty).
