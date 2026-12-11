/**
 * Virtual entities: armor stands, displays and dropped items that exist only as packets sent to chosen viewers.
 * Create them through {@code EidosScope#entities()}; the scope owns them and destroys them when it closes.
 * {@link me.stella.eidos.runtime.entity.VirtualEntity} lists who sees an entity and when changes are sent.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Setters never send from the calling thread: changes leave with a shared flush (at the end of the tick, or
 * within about 50 ms from other threads), or with the open {@code PacketFrame} if there is one.
 *
 * <h2>Example: a hologram that glides</h2>
 * <pre>{@code
 * EntityPosition pos = EntityPosition.of(world, x, y, z);
 * VirtualDisplayEntity hologram =
 *         scope.entities().createTextDisplay(pos, TextAppearance.of(Component.text("Shop")));
 * hologram.setAppearance(DisplayAppearance.builder()
 *         .billboard(DisplayAppearance.Billboard.CENTER)    // always faces the viewer
 *         .build());
 * hologram.setTeleportDuration(3);                           // the client glides over 3 ticks (150 ms)
 * hologram.addViewer(playerId);                              // seen only by viewers you add
 *
 * hologram.setPosition(pos.withPosition(x, y + 1, z));       // sent with the next flush, not right here
 * }</pre>
 */
package me.stella.eidos.runtime.entity;
