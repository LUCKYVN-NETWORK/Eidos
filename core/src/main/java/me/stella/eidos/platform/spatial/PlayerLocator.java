package me.stella.eidos.platform.spatial;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Read-only view of where online players are, safe to query from any thread and cheap enough for hot paths
 * (it never calls Bukkit). Answers come from the most recent published snapshot, refreshed about every 100 ms
 * (the configured snapshot period, at least 50 ms) and on teleports and world changes, so a result is at most
 * one refresh period stale: a player who just moved, joined or left may not be reflected yet.
 * <p>
 * Threading: any thread; nothing blocks. Lifecycle: not tied to a scope; after Eidos shut down the view is empty.
 * Returned {@link PlayerSnapshot}s and lists are immutable.
 */
public interface PlayerLocator {

    /**
     * The last known position of a player.
     *
     * @param playerId the player's UUID, not null
     * @return the snapshot, or {@code null} when the player is not online (or joined after the last refresh)
     */
    @Nullable
    PlayerSnapshot point(UUID playerId);

    /**
     * Number of online players in the current snapshot.
     *
     * @return the count
     */
    int size();

    /**
     * Players in a world within a radius of a point, by straight-line (3D) distance.
     *
     * @param worldId the world's UID, not null
     * @param x       X of the centre in blocks
     * @param y       Y of the centre in blocks
     * @param z       Z of the centre in blocks
     * @param radius  radius in blocks; a negative radius yields an empty list
     * @return an immutable list of matching players' UUIDs
     */
    List<UUID> nearby(UUID worldId, double x, double y, double z, double radius);
}
