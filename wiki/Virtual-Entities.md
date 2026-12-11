# Virtual Entities

Virtual entities exist only in packets sent to the players you choose. They never exist in Bukkit's world, never tick on the server, and cannot collide or be picked up.

All virtual entities are created through `scope.entities()` and belong to your [scope](Scopes-and-Reloading). **Nobody sees a virtual entity until you add viewers with `addViewer(playerUuid)`.**

---

## The 5 Entity Types

Create positions with `EntityPosition` (safe on any thread, unlike `Location`):

```java
EntityPosition pos = EntityPosition.of(worldId, 10.5, 65.0, 20.5);
// Or from a Bukkit Location:
// EntityPosition pos = EntityPosition.fromLocation(location);
```

### 1. Text Display (Floating Holograms)
```java
VirtualDisplayEntity label = scope.entities()
        .createTextDisplay(pos, Component.text("Shop"));
label.addViewer(playerId);
```

### 2. Block Display
```java
VirtualDisplayEntity block = scope.entities()
        .createBlockDisplay(pos, Material.DIAMOND_BLOCK);

// Or with a specific Bukkit block-state string:
VirtualDisplayEntity stairs = scope.entities()
        .createBlockDisplay(pos, Material.OAK_STAIRS, "minecraft:oak_stairs[half=top]");
```

### 3. Item Display
Defaults to `ItemDisplay.ItemDisplayTransform.FIXED` (matching vanilla):
```java
VirtualDisplayEntity sword = scope.entities()
        .createItemDisplay(pos, new ItemStack(Material.DIAMOND_SWORD));

// Or choose a render transform explicitly:
VirtualDisplayEntity trophy = scope.entities()
        .createItemDisplay(pos, new ItemStack(Material.GOLD_INGOT), ItemDisplay.ItemDisplayTransform.GROUND);
```

### 4. Armor Stand
Defaults to an invisible marker stand with no base plate and no gravity:
```java
VirtualArmorStandEntity stand = scope.entities().createArmorStand(pos);

// Or customize pose, name, scale, equipment, and riders:
ArmorStandState state = ArmorStandState.builder()
        .invisible(false)
        .arms(true)
        .customName(Component.text("Guard"))
        .customNameVisible(true)
        .headPose(10f, 0f, 0f)
        .equipment(EquipmentSlot.HEAD, new ItemStack(Material.IRON_HELMET))
        .build();
VirtualArmorStandEntity guard = scope.entities().createArmorStand(pos, state);
```

### 5. Dropped Item
Exists only in packets, so players cannot pick it up. Gravity is `false` by default:
```java
VirtualItemEntity coin = scope.entities().createItem(pos, new ItemStack(Material.GOLD_NUGGET));
```

---

## Controlling Who Sees an Entity

```java
entity.addViewer(playerId);          // Player can now see it when in range
entity.removeViewer(playerId);       // Despawns it for this player

entity.setVisible(false);            // Hide from all viewers (keeps viewer list)
entity.setVisible(true);             // Show again
```

Other helpful visibility controls:

| Method | What it does |
|---|---|
| `entity.lockVisibility()` / `unlockVisibility()` | Forces the entity hidden even if another part of your plugin calls `setVisible(true)`. |
| `entity.setViewerBlacklisted(playerId, true)` | Hides this specific entity from one player without removing them as a viewer. |
| `eidos.setGlobalViewerBlacklisted(playerId, true)` | Hides **all** virtual entities (across all plugins) from one player until lifted or disconnect. |
| `entity.pinViewer(playerId)` / `unpinViewer(playerId)` | Keeps the entity spawned anywhere in the same world, ignoring chunk loading, render range, and view limits. |
| `entity.setRenderRange(blocks)` | Sets a custom horizontal view distance in blocks for this entity (`0` restores the default). |

---

## Styling, Animation & Smooth Movement

Display settings (`DisplayAppearance`, `TextAppearance`, `Transform`, `ArmorStandState`) are **immutable**. Every model has `.builder()` and `.toBuilder()` so you can tweak one field while keeping the rest.

```java
// Make a text display always face the player and glow green
label.setAppearance(DisplayAppearance.builder()
        .billboard(DisplayAppearance.Billboard.CENTER)
        .glowing(true, 0x22C55E)
        .build());

// Update just the text while keeping line width, background, and flags
label.setText(Component.text("Open Now"));

// Or customize text style
label.setTextAppearance(TextAppearance.builder(Component.text("Custom"))
        .lineWidth(160)
        .alpha(220)                  // 0..255 (255 = fully opaque)
        .shadow(true)
        .seeThrough(false)
        .build());

// Scale up and rotate smoothly over 10 ticks (0.5 seconds)
label.setTransform(Transform.builder()
        .scale(1.5f)
        .leftRotationEulerDegrees(0f, 45f, 0f)
        .interpolationDuration(10)
        .build());

// Smoothly glide position changes over 3 ticks (clamped to 0..59 ticks)
label.setTeleportDuration(3);
```

### Moving entities efficiently
* `entity.setPosition(newPos)` moves the entity and re-evaluates which viewers are in range.
* `entity.setPositionFast(newPos)` moves the entity for current viewers, but only re-evaluates who is in range once it has moved **2 blocks** horizontally. Use `setPositionFast` for smooth frame-by-frame animations around fixed viewers.

Setting a position or style equal to the current value sends **zero packets**.

---

## Going Deeper

* **Full visibility checklist:** A viewer sees an entity only when **all** of these are true:
  1. Added with `addViewer(uuid)`
  2. `entity.isVisible()` is `true` and `entity.isDestroyed()` is `false`
  3. Not blacklisted (neither globally nor on this entity)
  4. Online in the same world as the entity
  5. For display entities, the viewer's client is `1.19.4` or newer
  6. Unless pinned with `pinViewer(uuid)`: the viewer's client has the entity's chunk loaded, the entity is within horizontal render range, and it fits within `virtual-entities.client-view-limit` (nearest first; unlimited by default).
* **`logicalViewers()` vs `renderedViewers()`:** `logicalViewers()` returns everyone you added; `renderedViewers()` returns the subset who currently have the entity spawned.
* **Type-safe display setters:** `setText`, `setTextAppearance`, `setBlock`, and `setItem` check the display's type and throw `IllegalStateException` if called on the wrong kind of display (for example, calling `setText` on a `BLOCK_DISPLAY`). Passing `null` to required setters throws `NullPointerException`.
* **Block data safety:** Passing an unrecognized `blockData` string to `createBlockDisplay` or `setBlock` does not crash packet construction; Eidos falls back safely when building packets for viewers.
* **When changes are sent:** Setters never send directly from your calling thread. Without an open [PacketFrame](Packet-Frames-and-Performance), changes leave in one bundle per viewer at the end of the tick (when changed on the main thread) or within ~50 ms (from other threads).
