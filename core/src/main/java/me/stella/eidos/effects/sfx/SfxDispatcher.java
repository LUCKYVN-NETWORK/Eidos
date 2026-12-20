package me.stella.eidos.effects.sfx;

import me.stella.eidos.runtime.model.EntityPosition;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Playback and lookup service for audio files compiled into vanilla Minecraft SFX sequences via Fourier
 * analysis, reachable from {@code EidosService#sfx()}.
 * <p>
 * Audio files in Eidos's shared {@code sfx/} directory ({@code .wav}, {@code .mp3}, {@code .ogg}) are decoded
 * and compiled asynchronously on startup into immutable sequences identified by {@link SfxId} (such as
 * {@code eidos:laser} for {@code laser.wav}). Plugins can also load their own scoped audio files through
 * {@link me.stella.eidos.api.ScopeSfx}.
 * <p>
 * <b>Delivery.</b> Active playbacks advance on a shared off-thread scheduler on a monotonic wall-clock
 * timeline, emitting at most one coalesced packet bundle per viewer per 50 ms tick across all concurrent
 * playbacks. Under connection congestion or OpenAL voice-budget pressure, lower-salience voices are shed
 * before higher-salience melody and impact voices. Area playback ({@code dispense}) is fire-and-forget and
 * returns nothing; viewers farther than the vanilla client audible limit for the sequence's peak volume are
 * skipped automatically. Targeted playback ({@code dispenseTo}) returns a future completing with the count of
 * distinct online recipients the playback started for ({@code 0} if the sequence is missing, disabled, or
 * shut down).
 * <p>
 * Threading: all methods may be called from any thread and never block. Lifecycle: playbacks started here are
 * shared (not bound to a plugin scope) and continue until they finish or Eidos shuts down; use
 * {@link me.stella.eidos.api.ScopeSfx} when playbacks should stop automatically when a plugin disables.
 * <p>
 * <b>Experimental:</b> synthesized SFX synthesis and APIs may change in future releases.
 */
@ApiStatus.Experimental
public interface SfxDispatcher {

    /**
     * Whether a compiled sequence with {@code id} is currently registered.
     *
     * @param id sequence identifier, not null
     * @return {@code true} if registered
     * @throws NullPointerException if {@code id} is null
     */
    boolean has(SfxId id);

    /**
     * Convenience overload parsing {@code id} via {@link SfxId#parse(String)}.
     *
     * @param id identifier string, not null or blank
     * @return {@code true} if registered
     */
    default boolean has(String id) {
        return has(SfxId.parse(id));
    }

    /**
     * Returns metadata about a registered sequence without exposing internal compiled arrays.
     *
     * @param id sequence identifier, not null
     * @return the sequence metadata if registered
     * @throws NullPointerException if {@code id} is null
     */
    Optional<SfxInfo> info(SfxId id);

    /**
     * Convenience overload parsing {@code id} via {@link SfxId#parse(String)}.
     *
     * @param id identifier string, not null or blank
     * @return the sequence metadata if registered
     */
    default Optional<SfxInfo> info(String id) {
        return info(SfxId.parse(id));
    }

    /**
     * Snapshot of all currently registered sequence identifiers across shared and scoped owners.
     *
     * @return immutable set of registered ids
     */
    Set<SfxId> ids();

    /**
     * Asynchronously rescans Eidos's shared {@code sfx/} directory, compiles its audio files off the main
     * thread, and atomically replaces shared sequences while leaving plugin-scoped sequences untouched.
     *
     * @return a future completing with the load report on Eidos's async pool, or an empty report if disabled or
     * shut down
     */
    CompletableFuture<SfxLoadReport> reload();

    /**
     * Asynchronously scans Eidos's shared {@code sfx/} directory ordered by file modification time (newest
     * first), queues only keys not already present in the internal registry, compiles them off the main thread
     * (reusing the compressed compute cache when available), and registers each new sequence immediately.
     * <p>
     * Threading: any thread; returns immediately and executes I/O and compilation on Eidos's virtual pool.
     * <p>
     * Lifecycle: newly registered sequences belong to Eidos's shared runtime and survive plugin reloads; returns
     * an empty report if disabled or shut down.
     *
     * @return a future completing with the load report for newly discovered keys
     */
    CompletableFuture<SfxLoadReport> loadNew();

    /**
     * Plays the sequence named {@code sfxId} with default options to players within {@code range} blocks of
     * {@code location}. Missing ids, unloaded worlds, and non-positive ranges are skipped silently.
     *
     * @param location origin in the world, not null
     * @param sfxId    sequence id string, not null or blank
     * @param range    audible search radius in blocks; non-positive plays to nobody
     */
    default void dispense(Location location, String sfxId, double range) {
        dispense(location, SfxRequest.of(sfxId), range);
    }

    /**
     * Plays the sequence {@code sfxId} with default options to players within {@code range} blocks of
     * {@code location}.
     *
     * @param location origin in the world, not null
     * @param sfxId    sequence identifier, not null
     * @param range    audible search radius in blocks; non-positive plays to nobody
     */
    default void dispense(Location location, SfxId sfxId, double range) {
        dispense(location, SfxRequest.of(sfxId), range);
    }

    /**
     * Plays {@code request} to players within {@code range} blocks of {@code location}. Fire-and-forget.
     *
     * @param location origin in the world, not null; an unloaded world is skipped silently
     * @param request  what to play, not null
     * @param range    audible search radius in blocks; non-positive plays to nobody
     * @throws NullPointerException if {@code location} or {@code request} is null
     */
    default void dispense(Location location, SfxRequest request, double range) {
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        dispense(world.getUID(), location.getX(), location.getY(), location.getZ(), request, range);
    }

    /**
     * Same as {@link #dispense(Location, SfxRequest, double)} using an {@link EntityPosition}.
     *
     * @param position origin in the world, not null
     * @param request  what to play, not null
     * @param range    audible search radius in blocks; non-positive or NaN plays to nobody
     * @throws NullPointerException if {@code position} or {@code request} is null
     */
    default void dispense(EntityPosition position, SfxRequest request, double range) {
        Objects.requireNonNull(position, "position cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        dispense(position.worldId(), position.x(), position.y(), position.z(), request, range);
    }

    /**
     * Plays {@code request} at explicit world coordinates to players within {@code range} blocks. Safe to call
     * from any thread without holding a {@link Location}.
     *
     * @param worldId target world UUID, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @param range   audible search radius in blocks; non-positive plays to nobody
     * @throws NullPointerException if {@code worldId} or {@code request} is null
     */
    void dispense(UUID worldId, double x, double y, double z, SfxRequest request, double range);

    /**
     * Plays {@code request} at a fixed world position to the listed players only, skipping offline players and
     * players in other worlds.
     *
     * @param players recipients by UUID, not null; null entries are ignored
     * @param worldId world the sound plays in, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @return a future completing with the number of online recipients in {@code worldId} for which playback
     * started; {@code 0} if the sequence is missing or Eidos shut down
     * @throws NullPointerException if {@code players}, {@code worldId}, or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, UUID worldId,
                                          double x, double y, double z, SfxRequest request);

    /**
     * Location form of {@link #dispenseTo(Collection, UUID, double, double, double, SfxRequest)}.
     *
     * @param players  recipients by UUID, not null
     * @param location origin in the world, not null; an unloaded world completes with {@code 0}
     * @param request  what to play, not null
     * @return a future with the recipient count for which playback started
     */
    default CompletableFuture<Integer> dispenseTo(Collection<UUID> players, Location location, SfxRequest request) {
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
     * Plays {@code request} to a single player, following their current position as each frame emits.
     *
     * @param player  recipient UUID, not null
     * @param request what to play, not null
     * @return a future with {@code 1} if playback started for the online player, or {@code 0} otherwise
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, SfxRequest request) {
        Objects.requireNonNull(player, "player cannot be null");
        return dispenseTo(Collections.singletonList(player), request);
    }

    /**
     * Convenience overload playing {@code sfxId} with default options to one player at their current position.
     *
     * @param player recipient UUID, not null
     * @param sfxId  sequence identifier, not null
     * @return a future with {@code 1} if started, or {@code 0} otherwise
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, SfxId sfxId) {
        return dispenseTo(player, SfxRequest.of(sfxId));
    }

    /**
     * Convenience overload playing {@code sfxId} with default options to one player at their current position.
     *
     * @param player recipient UUID, not null
     * @param sfxId  sequence identifier string, not null or blank
     * @return a future with {@code 1} if started, or {@code 0} otherwise
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, String sfxId) {
        return dispenseTo(player, SfxRequest.of(sfxId));
    }

    /**
     * Convenience overload playing {@code sfxId} with default options to each online recipient.
     *
     * @param players recipients by UUID, not null
     * @param sfxId   sequence identifier, not null
     * @return a future with the number of online recipients for which playback started
     */
    default CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SfxId sfxId) {
        return dispenseTo(players, SfxRequest.of(sfxId));
    }

    /**
     * Convenience overload playing {@code sfxId} with default options to each online recipient.
     *
     * @param players recipients by UUID, not null
     * @param sfxId   sequence identifier string, not null or blank
     * @return a future with the number of online recipients for which playback started
     */
    default CompletableFuture<Integer> dispenseTo(Collection<UUID> players, String sfxId) {
        return dispenseTo(players, SfxRequest.of(sfxId));
    }

    /**
     * Plays {@code request} to each listed online player at that player's current position as each frame emits.
     *
     * @param players recipients by UUID, not null; null entries are ignored
     * @param request what to play, not null
     * @return a future completing with the number of distinct online recipients for which playback started;
     * {@code 0} if the sequence is missing, no recipients are online, or Eidos shut down
     * @throws NullPointerException if {@code players} or {@code request} is null
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SfxRequest request);
}
