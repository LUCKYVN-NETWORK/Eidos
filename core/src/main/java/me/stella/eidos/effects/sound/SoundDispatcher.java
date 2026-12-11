package me.stella.eidos.effects.sound;

import me.stella.eidos.runtime.model.EntityPosition;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Packet-based sound distribution, from any thread, without touching the main thread.
 * <p>
 * Two shapes, one per kind of target. Area sounds ({@code dispense}) play to everyone within a range of a point
 * and are fire-and-forget: they return nothing, because the recipients are only known at flush time. Player
 * sounds ({@code dispenseTo}) play to chosen players and return a future with the number of players the effect was handed to for sending (not a delivery receipt: a congested connection can still shed cosmetic packets).
 * Ranges are 3D spheres in blocks.
 * <p>
 * <b>Delivery.</b> Area sounds are queued and sent by a flush task every 50 ms, never inside a
 * {@code PacketFrame}. Sounds queued in the same flush that share sound, category, volume, pitch and half-block
 * cell are merged (keeping the highest priority and the largest range). Sounds are lossy by design:
 * <ul>
 *     <li>when more than the configured number of sounds are pending in one flush (500 by default), the lowest
 *     priority ones are dropped first;</li>
 *     <li>per viewer, {@link SoundPriority#AMBIENT} sounds are shed on any congestion and
 *     {@link SoundPriority#IMPORTANT} sounds under heavy congestion; {@link SoundPriority#CRITICAL} is always
 *     kept;</li>
 *     <li>a viewer farther than 80% of the range hears an {@code IMPORTANT} sound as {@code AMBIENT};</li>
 *     <li>except {@code CRITICAL}, the same sound plays at most once per 50 ms per player and each player has a
 *     budget of about 20 sounds per second.</li>
 * </ul>
 * See {@link SoundPriority}. Player sounds are sent at once on the dispatcher's execution mode without merging,
 * cooldown or budget, but are still shed on congested connections according to priority.
 * <p>
 * Threading: all methods may be called from any thread and never block. Lifecycle: nothing here is owned by a
 * plugin scope; queued sounds are discarded and every method does nothing after Eidos shut down, with futures
 * completing with {@code 0}. Parameters are not null unless stated; a null argument throws
 * {@link NullPointerException}. A location whose world is not loaded is skipped silently.
 */
public interface SoundDispatcher {

    /**
     * Plays {@code sound} in the {@link org.bukkit.SoundCategory#MASTER} category with
     * {@link SoundPriority#IMPORTANT} to all players within {@code range} of {@code location}.
     * Equivalent to {@code dispense(location, SoundRequest.of(sound, volume, pitch), range)}.
     *
     * @param location where the sound plays, not null; a location whose world is not loaded is skipped
     * @param sound    the sound, not null
     * @param volume   volume, where 1.0 is full volume
     * @param pitch    pitch multiplier, where 1.0 is the original pitch
     * @param range    audible range in blocks; a non-positive range plays to nobody
     */
    default void dispense(Location location, Sound sound, float volume, float pitch, double range) {
        dispense(location, SoundRequest.of(sound, volume, pitch), range);
    }

    /**
     * Plays {@code request} to all players within {@code range} of {@code location}. Fire-and-forget: the
     * sound is queued for the next flush and may be merged or dropped.
     *
     * @param location where the sound plays, not null; a location whose world is not loaded is skipped silently
     * @param request  what to play, not null
     * @param range    audible range in blocks; a non-positive range plays to nobody
     * @throws NullPointerException if {@code location} or {@code request} is null
     */
    default void dispense(Location location, SoundRequest request, double range) {
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        dispense(world.getUID(), location.getX(), location.getY(), location.getZ(), request, range);
    }

    /**
     * Same as {@link #dispense(Location, SoundRequest, double)} using an {@link EntityPosition}.
     *
     * @param position where the sound plays, not null
     * @param request  what to play, not null
     * @param range    audible range in blocks; a non-positive or NaN range plays to nobody
     * @throws NullPointerException if {@code position} or {@code request} is null
     */
    default void dispense(EntityPosition position, SoundRequest request, double range) {
        Objects.requireNonNull(position, "position cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        dispense(position.worldId(), position.x(), position.y(), position.z(), request, range);
    }

    /**
     * Same as {@link #dispense(Location, SoundRequest, double)} for callers that hold no {@link Location}
     * (for example off the main thread).
     *
     * @param worldId world the sound plays in, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @param range   audible range in blocks; a non-positive range plays to nobody
     * @throws NullPointerException if {@code worldId} or {@code request} is null
     */
    void dispense(UUID worldId, double x, double y, double z, SoundRequest request, double range);

    /**
     * Plays {@code request} at a fixed position to the listed players only, skipping players that are
     * offline (not in the latest player snapshot) or in another world. The position is not checked against any
     * range. The sound is sent on the dispatcher's execution mode immediately, not on the 50 ms flush, and is
     * not merged; it is still shed for congested connections according to its priority.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param worldId world the sound plays in, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @return a future with the number of players the sound was handed to the traffic shaper for, completed on
     * the dispatcher's execution mode; {@code 0} after shutdown, and never an exception for dropped sounds
     * @throws NullPointerException if {@code players}, {@code worldId} or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, UUID worldId,
                                          double x, double y, double z, SoundRequest request);

    /**
     * Location form of {@link #dispenseTo(Collection, UUID, double, double, double, SoundRequest)}.
     *
     * @param players  recipients by id, not null
     * @param location where the sound plays, not null; a location whose world is not loaded is skipped
     *                 (the future completes with {@code 0})
     * @param request  what to play, not null
     * @return see the world-id form
     * @throws NullPointerException if {@code players}, {@code location} or {@code request} is null
     */
    default CompletableFuture<Integer> dispenseTo(Collection<UUID> players, Location location, SoundRequest request) {
        Objects.requireNonNull(players, "players cannot be null");
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        World world = location.getWorld();
        if (world == null) {
            return CompletableFuture.completedFuture(0);
        }
        return dispenseTo(players, world.getUID(), location.getX(), location.getY(), location.getZ(), request);
    }

    /**
     * Plays {@code request} to one player at their own current position. See
     * {@link #dispenseTo(Collection, SoundRequest)}.
     *
     * @param player  recipient by id, not null
     * @param request what to play, not null
     * @return a future with {@code 1} if handed to the traffic shaper, or {@code 0} if offline or shut down
     * @throws NullPointerException if {@code player} or {@code request} is null
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, SoundRequest request) {
        Objects.requireNonNull(player, "player cannot be null");
        return dispenseTo(Collections.singletonList(player), request);
    }

    /**
     * Plays {@code request} to each listed player at that player's own current position, as
     * {@code Player.playSound(Location, ...)} on the player's location would. Players without a position in
     * the latest player snapshot are skipped. Delivery follows
     * {@link #dispenseTo(Collection, UUID, double, double, double, SoundRequest)}.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param request what to play, not null
     * @return a future with the number of players the sound was handed to the traffic shaper for
     * @throws NullPointerException if {@code players} or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SoundRequest request);
}
