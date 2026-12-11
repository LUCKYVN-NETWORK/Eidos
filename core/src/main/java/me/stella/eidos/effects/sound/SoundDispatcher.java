package me.stella.eidos.effects.sound;

import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Packet-based sound distribution.
 *
 * <p>All methods may be called from any thread. Sounds are queued and sent by a flush task every 50 ms
 * (they do not join an open {@code PacketFrame}); sounds queued in the same tick that share sound, category,
 * volume, pitch and half-block cell are merged. Sounds may be dropped under load, see {@link SoundPriority}.
 * After Eidos shut down, every method does nothing and the futures complete with {@code 0}.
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
     * @param pitch    pitch multiplier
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
     * Same as {@link #dispense(Location, SoundRequest, double)} for callers that hold no {@link Location}
     * (for example off the main thread).
     *
     * @param worldId world the sound plays in, not null
     * @param x       X coordinate
     * @param y       Y coordinate
     * @param z       Z coordinate
     * @param request what to play, not null
     * @param range   audible range in blocks; a non-positive range plays to nobody
     * @throws NullPointerException if {@code worldId} or {@code request} is null
     */
    void dispense(UUID worldId, double x, double y, double z, SoundRequest request, double range);

    /**
     * Plays {@code request} at a fixed position to the listed players only, skipping players that are
     * offline or in another world. The sound is sent on the dispatcher's execution mode immediately, not on
     * the 50 ms flush, and is not merged; it is still shed for congested connections according to its
     * priority.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param worldId world the sound plays in, not null
     * @param x       X coordinate
     * @param y       Y coordinate
     * @param z       Z coordinate
     * @param request what to play, not null
     * @return a future with the number of players the sound was handed to the traffic shaper for
     * ({@code 0} after shutdown, never an exception for dropped sounds)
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
     * Plays {@code request} to each listed player at that player's own current position, as
     * {@code Player.playSound(Location, ...)} on the player's location would. Players without a position in
     * the latest spatial snapshot are skipped. Delivery follows
     * {@link #dispenseTo(Collection, UUID, double, double, double, SoundRequest)}.
     *
     * @param players recipients by id, not null; null entries are ignored
     * @param request what to play, not null
     * @return a future with the number of players the sound was handed to the traffic shaper for
     * @throws NullPointerException if {@code players} or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SoundRequest request);
}
