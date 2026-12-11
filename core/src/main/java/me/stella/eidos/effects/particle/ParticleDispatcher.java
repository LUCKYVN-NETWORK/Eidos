package me.stella.eidos.effects.particle;

import me.stella.eidos.runtime.model.EntityPosition;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Packet-based particle distribution, from any thread, without touching the main thread.
 *
 * <p>Two shapes, one per kind of target. Area particles ({@code dispense}, {@code dispenseBatch}) show to
 * everyone within a range of a point and are fire-and-forget: they return nothing, because the recipients are
 * only known at flush time. Player particles ({@code dispenseTo}) show to chosen players and return a future with
 * the number of players the effect was handed to for sending. Ranges are 3D spheres in blocks.
 *
 * <p><b>Delivery.</b> Inside an open {@code PacketFrame} on the calling thread, particles join that frame and are
 * sent when it closes, in the same bundle as the frame's entity updates. Otherwise they are queued and sent by a
 * flush task every 50 ms, one bundle per viewer. Particles are cosmetic and best effort: they are dropped for
 * viewers whose connection is congested or over its cosmetic budget, and when more than 4096 batches are
 * pending. Invalid requests ({@link ParticleRequest#isValid()}) are dropped. The count in a returned future is the
 * number of players matched with a live connection; it does not mean every packet survived shedding.
 *
 * <p>Threading: all methods may be called from any thread and never block; futures complete on the engine's
 * lanes, and a future from inside an open frame completes only after that frame closes, so never wait for it
 * before closing the frame. Lifecycle: nothing here is owned by a plugin scope; queued particles are discarded
 * and every method does nothing after Eidos shut down, with futures completing with {@code 0}. Parameters are not
 * null unless stated; a null argument throws {@link NullPointerException}. A location whose world is not loaded
 * is skipped silently.
 */
public interface ParticleDispatcher {

    /**
     * Shows {@code count} particles at {@code location} to all players within {@code range}, with the defaults
     * of {@link ParticleRequest#of(Particle, int)}: no spread, speed 1 (as Bukkit's
     * {@code World.spawnParticle(particle, location, count)}), without the {@code forced} and
     * {@code alwaysShown} flags. Particles that need data are invalid here; use
     * {@link #dispense(Location, ParticleRequest, double)}.
     *
     * @param location where the particles appear, not null; a location whose world is not loaded is skipped
     * @param particle the particle type, not null
     * @param count    number of particles
     * @param range    distance in blocks within which players receive it; a non-positive range reaches nobody
     */
    default void dispense(Location location, Particle particle, int count, double range) {
        dispense(location, ParticleRequest.of(particle, count), range);
    }

    /**
     * Shows {@code request} at {@code location} to all players within {@code range}. Fire-and-forget.
     *
     * @param location where the particles appear, not null; a location whose world is not loaded is skipped silently
     * @param request  what to show, not null
     * @param range    distance in blocks within which players receive it; a non-positive range reaches nobody.
     *                 Ranges beyond the client's particle distance (32 blocks) need
     *                 {@link ParticleRequest#forced()} to be visible.
     * @throws NullPointerException if {@code location} or {@code request} is null
     */
    default void dispense(Location location, ParticleRequest request, double range) {
        Objects.requireNonNull(request, "request cannot be null");
        dispenseBatch(location, Collections.singletonList(request), range);
    }

    /**
     * Same as {@link #dispense(Location, ParticleRequest, double)} using an {@link EntityPosition}.
     *
     * @param position where the particles appear, not null
     * @param request  what to show, not null
     * @param range    distance in blocks within which players receive it; a non-positive or NaN range reaches nobody
     * @throws NullPointerException if {@code position} or {@code request} is null
     */
    default void dispense(EntityPosition position, ParticleRequest request, double range) {
        Objects.requireNonNull(position, "position cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        dispense(position.worldId(), position.x(), position.y(), position.z(), request, range);
    }

    /**
     * Same as {@link #dispense(Location, ParticleRequest, double)} for callers that hold no {@link Location}
     * (for example off the main thread).
     *
     * @param worldId world the particles appear in, not null
     * @param x       X coordinate
     * @param y       Y coordinate
     * @param z       Z coordinate
     * @param request what to show, not null
     * @param range   distance in blocks within which players receive it; a non-positive range reaches nobody
     * @throws NullPointerException if {@code worldId} or {@code request} is null
     */
    default void dispense(UUID worldId, double x, double y, double z, ParticleRequest request, double range) {
        Objects.requireNonNull(request, "request cannot be null");
        dispenseBatch(worldId, x, y, z, Collections.singletonList(request), range);
    }

    /**
     * Shows several requests at one position as one unit (one send per viewer). Fire-and-forget.
     *
     * @param location where the particles appear, not null; a location whose world is not loaded is skipped silently
     * @param batch    what to show, not null; null entries are ignored
     * @param range    distance in blocks within which players receive it; a non-positive range reaches nobody
     * @throws NullPointerException if {@code location} or {@code batch} is null
     */
    default void dispenseBatch(Location location, Collection<ParticleRequest> batch, double range) {
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(batch, "batch cannot be null");
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        dispenseBatch(world.getUID(), location.getX(), location.getY(), location.getZ(), batch, range);
    }

    /**
     * World-id form of {@link #dispenseBatch(Location, Collection, double)}.
     *
     * @param worldId world the particles appear in, not null
     * @param x       X coordinate
     * @param y       Y coordinate
     * @param z       Z coordinate
     * @param batch   what to show, not null; null entries are ignored
     * @param range   distance in blocks within which players receive it; a non-positive range reaches nobody
     * @throws NullPointerException if {@code worldId} or {@code batch} is null
     */
    void dispenseBatch(UUID worldId, double x, double y, double z, Collection<ParticleRequest> batch, double range);

    /**
     * Shows pinned particles to the listed players only. Each player receives the entries that are in the
     * world the player is currently in.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param batch   particles with their positions, not null; null entries are ignored
     * @return a future with the number of players the particles were handed to the traffic shaper for
     * ({@code 0} when dropped, after shutdown, or when no listed player is online); completes after the next flush,
     * or after the frame closes when called inside an open frame
     * @throws NullPointerException if {@code players} or {@code batch} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, Collection<PositionedParticle> batch);

    /**
     * Shows {@code request} to one player at their own position. See
     * {@link #dispenseTo(Collection, ParticleRequest)}.
     *
     * @param player  recipient by id, not null
     * @param request what to show, not null
     * @return a future with {@code 1} if handed to the traffic shaper, or {@code 0} if offline or shut down
     * @throws NullPointerException if {@code player} or {@code request} is null
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, ParticleRequest request) {
        Objects.requireNonNull(player, "player cannot be null");
        return dispenseTo(Collections.singletonList(player), request);
    }

    /**
     * Shows {@code request} to each listed player at that player's own position (taken from the latest
     * spatial snapshot at the time of the call). Players without a position are skipped. Players at the
     * same position share one packet sequence.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param request what to show, not null
     * @return a future with the number of players the particles were handed to the traffic shaper for
     * @throws NullPointerException if {@code players} or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, ParticleRequest request);
}
