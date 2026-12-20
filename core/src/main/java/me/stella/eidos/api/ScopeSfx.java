package me.stella.eidos.api;

import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxLoadReport;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.runtime.model.EntityPosition;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Plugin-owned synthesized SFX registration and playback through one {@link EidosScope}.
 * <p>
 * Sequences loaded here are namespaced under this scope's plugin name and compiled asynchronously off the main
 * thread. Both registered sequences and playbacks started through this interface belong to the scope: when the
 * scope closes, in-flight compilations are cancelled, owned sequences are unregistered, and active playbacks
 * stop emitting further frames cleanly.
 * <p>
 * Loading and playback are safe against a concurrent {@link EidosScope#close()}: operations either bind cleanly
 * to the open scope (so close tears them down) or fail with {@link IllegalStateException} / cancellation and
 * leave nothing registered or playing.
 * <p>
 * <b>Experimental:</b> synthesized SFX synthesis and APIs may change in future releases.
 */
@ApiStatus.Experimental
public interface ScopeSfx {

    /**
     * Builds a scoped {@link SfxId} in this plugin's namespace for {@code relativePath}.
     *
     * @param relativePath relative name or path (with or without audio extension), not null or blank
     * @return the namespaced identifier
     * @throws IllegalArgumentException if {@code relativePath} is blank or invalid
     * @throws NullPointerException     if {@code relativePath} is null
     */
    SfxId id(String relativePath);

    /**
     * Recursively scans {@code directory} for {@code .wav}, {@code .mp3}, and {@code .ogg} files, decodes and
     * Fourier-compiles them asynchronously off the main thread, and registers the resulting sequences under this
     * scope's namespace.
     * <p>
     * Threading: any thread; returns immediately and executes compilation on Eidos's bounded async pool.
     * <p>
     * Lifecycle: owned by this scope; if the scope closes while loading is in flight, pending compilations are
     * cancelled and no late registrations survive.
     *
     * @param directory directory to scan, not null
     * @return a future completing with the load report (individual file failures are recorded in the report)
     * @throws IllegalStateException if this scope is already closed
     * @throws NullPointerException  if {@code directory} is null
     */
    CompletableFuture<SfxLoadReport> loadDirectory(Path directory);

    /**
     * Recursively scans {@code directory} ordered by file modification time (newest first), queues only keys
     * not already present in the internal registry, compiles them asynchronously off the main thread (reusing
     * the compressed compute cache when available), and registers each new sequence under this scope's
     * namespace.
     * <p>
     * Threading: any thread; returns immediately and executes I/O and compilation on Eidos's virtual pool.
     * <p>
     * Lifecycle: owned by this scope; if the scope closes while loading is in flight, pending compilations are
     * cancelled and no late registrations survive.
     *
     * @param directory directory to scan, not null
     * @return a future completing with the load report for newly discovered keys
     * @throws IllegalStateException if this scope is already closed
     * @throws NullPointerException  if {@code directory} is null
     */
    CompletableFuture<SfxLoadReport> loadNew(Path directory);

    /**
     * Decodes and Fourier-compiles {@code file} asynchronously, registering it under the id derived from its
     * filename inside this scope's namespace.
     *
     * @param file audio file ({@code .wav}, {@code .mp3}, or {@code .ogg}), not null
     * @return a future completing with the registered {@link SfxId}
     * @throws IllegalStateException if this scope is already closed
     * @throws NullPointerException  if {@code file} is null
     */
    CompletableFuture<SfxId> loadFile(Path file);

    /**
     * Decodes and Fourier-compiles {@code file} asynchronously, registering it under {@code relativeName}
     * inside this scope's namespace.
     *
     * @param file         audio file ({@code .wav}, {@code .mp3}, or {@code .ogg}), not null
     * @param relativeName path/name suffix for the id (with or without extension), not null or blank
     * @return a future completing with the registered {@link SfxId}
     * @throws IllegalStateException if this scope is already closed
     * @throws NullPointerException  if {@code file} or {@code relativeName} is null
     */
    CompletableFuture<SfxId> loadFile(Path file, String relativeName);

    /**
     * Unregisters a sequence owned by this scope. Sequences owned by other scopes or Eidos itself are untouched.
     *
     * @param id sequence identifier, not null
     * @return {@code true} if an owned sequence was removed
     * @throws NullPointerException if {@code id} is null
     */
    boolean unregister(SfxId id);

    /**
     * Unregisters every sequence owned by this scope while keeping the scope open.
     *
     * @return number of owned sequences removed
     */
    int unregisterAll();

    /**
     * Number of compiled sequences currently registered to this scope.
     *
     * @return owned sequence count
     */
    int count();

    /**
     * Starts an area playback owned by this scope. See {@link #dispense(UUID, double, double, double, SfxRequest, double)}.
     *
     * @param location origin in the world, not null
     * @param request  what to play, not null
     * @param range    audible search radius in blocks; non-positive plays to nobody
     * @throws IllegalStateException if this scope is closed
     */
    default void dispense(Location location, SfxRequest request, double range) {
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        World world = location.getWorld();
        if (world == null) {
            if (!isScopeOpen()) {
                throw new IllegalStateException("Scope is closed");
            }
            return;
        }
        dispense(world.getUID(), location.getX(), location.getY(), location.getZ(), request, range);
    }

    /**
     * Starts an area playback owned by this scope using an {@link EntityPosition}.
     *
     * @param position origin in the world, not null
     * @param request  what to play, not null
     * @param range    audible search radius in blocks; non-positive plays to nobody
     * @throws IllegalStateException if this scope is closed
     */
    default void dispense(EntityPosition position, SfxRequest request, double range) {
        Objects.requireNonNull(position, "position cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        dispense(position.worldId(), position.x(), position.y(), position.z(), request, range);
    }

    /**
     * Starts a scoped area playback of {@code request} (which may reference either a shared or scoped sequence).
     * Closing this scope stops emitting further frames of the playback.
     *
     * @param worldId target world UUID, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @param range   audible search radius in blocks; non-positive plays to nobody
     * @throws IllegalStateException if this scope is closed
     * @throws NullPointerException  if {@code worldId} or {@code request} is null
     */
    void dispense(UUID worldId, double x, double y, double z, SfxRequest request, double range);

    /**
     * Starts a scoped targeted playback at a fixed world position for the listed players.
     *
     * @param players recipients by UUID, not null
     * @param worldId world UUID, not null
     * @param x       X coordinate in blocks
     * @param y       Y coordinate in blocks
     * @param z       Z coordinate in blocks
     * @param request what to play, not null
     * @return a future completing with the number of online recipients in {@code worldId} for which playback
     * started
     * @throws IllegalStateException if this scope is closed
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, UUID worldId,
                                          double x, double y, double z, SfxRequest request);

    /**
     * Starts a scoped targeted playback following a single player's current position.
     *
     * @param player  recipient UUID, not null
     * @param request what to play, not null
     * @return a future completing with {@code 1} if started for the online player, or {@code 0} otherwise
     * @throws IllegalStateException if this scope is closed
     */
    default CompletableFuture<Integer> dispenseTo(UUID player, SfxRequest request) {
        Objects.requireNonNull(player, "player cannot be null");
        return dispenseTo(Collections.singletonList(player), request);
    }

    /**
     * Starts a scoped targeted playback following each listed online player's current position.
     *
     * @param players recipients by UUID, not null
     * @param request what to play, not null
     * @return a future completing with the number of distinct online recipients for which playback started
     * @throws IllegalStateException if this scope is closed
     */
    CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SfxRequest request);

    /** Internal helper for default Location check without leaking engine state. */
    boolean isScopeOpen();
}
