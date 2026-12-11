# Packet Frames & Performance

When your plugin updates several virtual entities and spawns particles during the same tick, sending each change separately wastes bandwidth. A `PacketFrame` lets you group those changes together so each player receives **one combined send** when the frame closes.

---

## Grouping Updates with `PacketFrame`

Think of a `PacketFrame` like putting several letters into one envelope instead of mailing them one by one:

```java
try (PacketFrame frame = eidos.openPacketFrame()) {
    label.setPosition(pos.offset(0, 1.0, 0));
    label.setText(Component.text("Updated!"));
    eidos.particles().dispense(pos, ParticleRequest.of(Particle.END_ROD, 5), 24.0);
} // Everything is bundled and sent here — at most one send per player
```

### Four Rules to Remember

1. **Always use `try`-with-resources (and close on the same thread):** A `PacketFrame` belongs to the thread that opened it. Leaving a frame unclosed keeps collecting on that thread and never sends.
2. **Nesting is safe:** If a helper method calls `openPacketFrame()` while a frame is already open on that thread, it gets a no-op frame and its work still joins the outer frame.
3. **Sounds never join a frame:** Area sounds have their own 50 ms flush schedule and are sent separately.
4. **Never wait on a particle future inside an open frame:** `eidos.particles().dispenseTo(...)` completes its `CompletableFuture` only *after* the frame closes. Calling `.get()` or `.join()` before the `try` block ends will hang.

> [!NOTE]
> Entity updates join a frame for entities that already have rendered viewers. Initial spawns still go through Eidos's normal visibility check.

---

## How Eidos Keeps Connections Healthy

Even without a `PacketFrame`, Eidos protects players from lag spikes and disconnects:

* **Bundle chunking & pacing:** Large bursts are split into chunks of at most `128` packets (`network.max-bundle-packets`) and spaced out gently so keep-alives and combat packets still get through.
* **Dropping cosmetics first when busy:** If a player's connection is backed up or over its per-tick budget, decorative packets (particles and `AMBIENT` sounds) are dropped first. Entity spawns and removals are **never** dropped.
* **Skipping duplicate updates:** Setting an entity's position, text, or appearance to the exact same value it already has sends **zero packets**.
* **One batched removal:** Destroying many entities at once (or closing a scope) sends a single grouped remove packet per affected viewer.

---

## Practical Performance Checklist

* **Use `setPositionFast` for animations:** When moving a display every tick around stationary players, `setPositionFast` skips re-checking view ranges until the entity has moved 2 blocks.
* **Reuse immutable objects and flows:** Keep constant `SoundRequest`, `ParticleRequest`, `DisplayAppearance`, and `LaneFlow` instances in `static final` fields instead of rebuilding them every tick.
* **Batch nearby particles:** If you spawn multiple particle types at the same spot, pass them as a list to `dispenseBatch(...)` instead of calling `dispense(...)` in a loop.
* **Use `PacketFrame` for multi-entity scenes:** Wrap coordinated updates (for example, moving a boss bar display + its particle ring) in `try (PacketFrame f = eidos.openPacketFrame())`.
* **Store `UUID`, never `Player`:** Keep player UUIDs in your own maps and sets so disconnected `Player` objects can be garbage-collected immediately.
