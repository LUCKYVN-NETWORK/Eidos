/**
 * Playing sounds with packets: {@link me.stella.eidos.effects.sound.SoundDispatcher} from
 * {@code EidosService#sounds()}, built from immutable {@link me.stella.eidos.effects.sound.SoundRequest}s with a
 * {@link me.stella.eidos.effects.sound.SoundPriority}. The dispatcher class itself is engine-only.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Area sounds ({@code dispense}) are fire-and-forget and lossy by design; player sounds ({@code dispenseTo})
 * return a {@code CompletableFuture<Integer>} with the number of players the effect was handed to for sending (not a delivery receipt: a congested connection can still shed cosmetic packets). The drop rules are described
 * on {@link me.stella.eidos.effects.sound.SoundDispatcher} and {@link me.stella.eidos.effects.sound.SoundPriority}.
 * Sounds never join a {@code PacketFrame}.
 *
 * <h2>Example</h2>
 * <pre>{@code
 * SoundRequest pling = SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.2f);
 *
 * // Everyone within 24 blocks of the point; returns nothing, may be merged or dropped under load.
 * eidos.sounds().dispense(world, 10, 64, 10, pling.withPriority(SoundPriority.AMBIENT), 24);
 *
 * // Chosen players only, at each player's own position; the future counts the players it was handed to.
 * CompletableFuture<Integer> heard =
 *         eidos.sounds().dispenseTo(List.of(playerId), pling.withPriority(SoundPriority.CRITICAL));
 * }</pre>
 */
package me.stella.eidos.effects.sound;
