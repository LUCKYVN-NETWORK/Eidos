package me.stella.eidos.platform.spatial;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Read-only view of where online players are, safe to query from any thread. Answers come from the most recent
 * published snapshot (refreshed about every 100 ms and on teleports and world changes), never from Bukkit.
 */
public interface PlayerLocator {

    /** The last known position of {@code playerId}, or {@code null} when the player is not online. */
    @Nullable
    PlayerSnapshot point(UUID playerId);

    /** Number of online players in the current snapshot. */
    int size();

    /** Players in {@code worldId} within {@code radius} blocks of the point, by straight-line distance. */
    List<UUID> nearby(UUID worldId, double x, double y, double z, double radius);
}
