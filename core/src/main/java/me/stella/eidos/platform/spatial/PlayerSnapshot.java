package me.stella.eidos.platform.spatial;

import me.stella.eidos.runtime.model.EntityPosition;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of an online player's world, position, send view distance, and opaque network connection
 * handle, as of the last refresh of the {@link PlayerLocator}.
 *
 * @param playerId         the player's UUID, not null
 * @param worldId          the world the player was in, not null
 * @param x                X in blocks
 * @param y                Y in blocks
 * @param z                Z in blocks
 * @param connectionHandle opaque handle of the player's connection for the platform bridge, or {@code null} when
 *                         none is known; plugins normally ignore it
 * @param sendViewDistance the player's chunk send radius in chunks, {@code 0} when unknown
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

    /**
     * This snapshot with another send view distance.
     *
     * @param chunks the radius in chunks; negative values become 0
     * @return the new snapshot
     */
    public PlayerSnapshot withSendViewDistance(int chunks) {
        return new PlayerSnapshot(playerId, worldId, x, y, z, connectionHandle, chunks);
    }

    /**
     * Copies this snapshot's world and coordinates into an {@link EntityPosition} with zero yaw and pitch.
     *
     * @return the position
     */
    public EntityPosition toPosition() {
        return EntityPosition.of(worldId, x, y, z);
    }
}
