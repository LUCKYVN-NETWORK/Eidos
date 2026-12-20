# Sounds & Particles

Eidos sends sounds and particles directly as packets, so you can call them safely from **any thread** without hopping to the main server thread.

Every method follows one simple parameter order:
**target first, then request, then range** (in blocks, measured as a 3D sphere).

---

## Two Ways to Target Effects

1. **Area effects (`dispense`)** — play to everyone within `range` blocks of a spot. These return nothing (`void`) because Eidos picks the nearby players when it flushes.
2. **Player effects (`dispenseTo`)** — play only to the players you list (at their own current position or at a fixed position). These return a `CompletableFuture<Integer>`.

---

## Playing Sounds (`eidos.sounds()`)

### Quick example
```java
// Area sound using a Bukkit Sound (plays to everyone within 24 blocks)
eidos.sounds().dispense(location, Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.2f, 24.0);

// Or using a SoundRequest and a namespaced key (works off the main thread too)
SoundRequest pling = SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.2f)
        .withCategory(SoundCategory.PLAYERS)
        .withPriority(SoundPriority.CRITICAL);

// Play directly to one player at their current location
CompletableFuture<Integer> handed = eidos.sounds().dispenseTo(playerId, pling);
```

### Choosing a `SoundPriority`
* `SoundPriority.AMBIENT` — decorative background sounds; first to be dropped if a player's connection is busy.
* `SoundPriority.IMPORTANT` *(default)* — normal gameplay sounds; kept unless the connection is heavily backed up.
* `SoundPriority.CRITICAL` — UI clicks, alerts, or key feedback; always kept and skips cooldowns.

---

## Showing Particles (`eidos.particles()`)

### Quick example
```java
// Simple burst at a location (no spread, speed 1.0)
eidos.particles().dispense(location, Particle.END_ROD, 8, 24.0);

// Custom spread, speed, and range from any thread
EntityPosition pos = EntityPosition.of(worldId, x, y, z);
ParticleRequest sparkle = ParticleRequest.of(Particle.END_ROD, 8, 0.2f, 0.2f, 0.2f, 0.01f);
eidos.particles().dispense(pos, sparkle, 24.0);
```

### Important: Vanilla Defaults vs Paper's `spawnParticle`
Unlike Paper's `World.spawnParticle`, Eidos matches **vanilla gameplay defaults**:
* Particles are **not** forced beyond the client's normal particle distance (~32 blocks).
* Clients with their particle setting on **Minimal** may hide them.

If you want a particle to be seen from far away or regardless of client settings, opt in explicitly:

```java
ParticleRequest beacon = ParticleRequest.of(Particle.END_ROD, 1)
        .forced()         // Show beyond 32 blocks
        .alwaysShown();   // Show even on "Minimal" client particle setting

eidos.particles().dispenseTo(playerId, beacon);
```

### Particles with data and batches
* For particles that require data (such as `DUST` (`Particle.DustOptions`) or `BLOCK` (`BlockData`)), attach it with `.withData(data)`.
* To send several particle bursts together as one unit per player, use `dispenseBatch(location, listOfRequests, range)` or `dispenseTo(players, listOfPositionedParticles)` with `PositionedParticle.at(location, request)`.

---

## Going Deeper

* **What the `CompletableFuture<Integer>` means:** `dispenseTo` returns the number of online, matching players handed off to Eidos's connection shaper. It is **not** a delivery receipt — if a player's connection is severely congested, decorative packets (like particles or `AMBIENT` sounds) can still be dropped before reaching the network.
* **Silent skips:** Unloaded worlds, offline players, `null` entries inside a `Collection`, and non-positive or `NaN` ranges are skipped silently (never throwing an exception). After Eidos shuts down, all dispatcher methods do nothing and `dispenseTo` futures complete with `0`.
* **How area sound spam protection works:**
  * Area sounds are collected and sent every **50 ms** (they **never** join a [PacketFrame](Packet-Frames-and-Performance)).
  * Sounds in the same 50 ms window that share the same sound, category, volume, pitch, and half-block cell are merged into one.
  * When more than `effects.sound.max-per-tick` sounds (default `500`) wait in one 50 ms flush, lower-priority sounds are dropped first.
  * Non-`CRITICAL` area sounds have a 50 ms per-sound cooldown and a ~20 sounds/second per-player budget; listeners farther than 80% of `range` hear `IMPORTANT` sounds as `AMBIENT`.
  * Targeted `dispenseTo` sounds bypass merging, cooldowns, and the 50 ms flush — they send right away on `execution.effect-mode`.
* **How particles join frames:** If you call `eidos.particles()` while a [PacketFrame](Packet-Frames-and-Performance) is open on the same thread, those particles are bundled with the frame's entity updates when the frame closes. Otherwise they flush every 50 ms.

> [!TIP]
> Want to play custom `.wav`, `.ogg`, or `.mp3` files using vanilla sounds (no resource pack)? See the experimental [Synthesized SFX](Synthesized-SFX) guide.
