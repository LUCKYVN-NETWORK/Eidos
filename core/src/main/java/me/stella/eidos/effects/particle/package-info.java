/**
 * Showing particles with packets: {@link me.stella.eidos.effects.particle.ParticleDispatcher} from
 * {@code EidosService#particles()}, built from immutable {@link me.stella.eidos.effects.particle.ParticleRequest}s.
 * The dispatcher class itself is engine-only.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Area particles ({@code dispense}, {@code dispenseBatch}) are fire-and-forget; player particles
 * ({@code dispenseTo}) return a {@code CompletableFuture<Integer>} with the number of players the effect was handed to for sending (not a delivery receipt: a congested connection can still shed cosmetic packets).
 * Requests default to vanilla gameplay particles (not forced, not always shown), unlike Paper's
 * {@code World.spawnParticle}, which forces them; opt in with {@code forced()} and {@code alwaysShown()}.
 * Particles are cosmetic and best effort, and join the {@code PacketFrame} open on the calling thread.
 *
 * <h2>Example</h2>
 * <pre>{@code
 * // Vanilla gameplay particles: not forced, respect the client's particle setting.
 * eidos.particles().dispense(world, 10, 65, 10, ParticleRequest.of(Particle.END_ROD, 8, 0.2f, 0.2f, 0.2f, 0.01f), 24);
 *
 * // Visible from far away and with minimal particles: opt in explicitly.
 * ParticleRequest beacon = ParticleRequest.of(Particle.END_ROD, 1).forced().alwaysShown();
 * CompletableFuture<Integer> shown = eidos.particles().dispenseTo(List.of(playerId), beacon);
 * }</pre>
 */
package me.stella.eidos.effects.particle;
