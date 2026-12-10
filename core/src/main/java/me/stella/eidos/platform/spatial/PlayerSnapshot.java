package me.stella.eidos.platform.spatial;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of an online player's world, position, send view distance, and opaque network connection
 * handle. {@code sendViewDistance} is the player's chunk send radius in chunks, {@code 0} when unknown.
 */
public record PlayerSnapshot(
        UUID playerId,
        UUID worldId,
        double x,
        double y,
        double z,
        @Nullable Object connectionHandle,
        int sendViewDistance
) {
    public PlayerSnapshot {
        Objects.requireNonNull(playerId, "playerId cannot be null");
        Objects.requireNonNull(worldId, "worldId cannot be null");
        sendViewDistance = Math.max(0, sendViewDistance);
    }

    public PlayerSnapshot(UUID playerId, UUID worldId, double x, double y, double z, @Nullable Object connectionHandle) {
        this(playerId, worldId, x, y, z, connectionHandle, 0);
    }

    public PlayerSnapshot(UUID playerId, UUID worldId, double x, double y, double z) {
        this(playerId, worldId, x, y, z, null, 0);
    }

    /** This snapshot with another send view distance. */
    public PlayerSnapshot withSendViewDistance(int chunks) {
        return new PlayerSnapshot(playerId, worldId, x, y, z, connectionHandle, chunks);
    }
}
