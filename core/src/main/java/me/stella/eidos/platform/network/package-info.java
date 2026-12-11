/**
 * Packet grouping for plugins: {@link me.stella.eidos.platform.network.PacketFrame}, opened with
 * {@code EidosService#openPacketFrame()}. Everything else in this package (traffic shaper, pipelines,
 * backpressure, frame coordinator) is engine-only.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * A frame is thread-local: it groups what the opening thread does while it is open, and must be closed on that
 * thread. Entity updates for entities that already have rendered viewers and particles dispensed on that thread
 * join it; sounds never do (they have their own 50 ms flush), and Eidos sends no title, action-bar or boss-bar
 * packets.
 *
 * <h2>Example: one send per viewer for an update and its particles</h2>
 * <pre>{@code
 * try (PacketFrame frame = eidos.openPacketFrame()) {          // close on this same thread
 *     label.setPosition(EntityPosition.of(world, x, y + 2.2, z));              // joins the frame
 *     eidos.particles().dispense(world, x, y, z, ParticleRequest.of(Particle.END_ROD, 5), 16);   // joins too
 * }                                                             // one send per viewer happens here
 *
 * // Sounds never join a frame: they are merged and flushed every 50 ms on their own.
 * eidos.sounds().dispense(world, x, y, z,
 *         SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.0f), 16);
 * }</pre>
 */
package me.stella.eidos.platform.network;
