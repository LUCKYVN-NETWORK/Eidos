package me.stella.eidos.platform.spatial;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of an online player's world, position, and opaque network connection handle.
 */
public record PlayerSnapshot(
        UUID playerId,
        UUID worldId,
        double x,
        double y,
        double z,
        @Nullable Object connectionHandle
) {
    public PlayerSnapshot {
        Objects.requireNonNull(playerId, "playerId cannot be null");
        Objects.requireNonNull(worldId, "worldId cannot be null");
    }

    public PlayerSnapshot(UUID playerId, UUID worldId, double x, double y, double z) {
        this(playerId, worldId, x, y, z, null);
    }
}
