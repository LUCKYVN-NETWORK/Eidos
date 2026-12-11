package me.stella.eidos.runtime.model;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable, thread-safe world position and orientation.
 *
 * @param worldId the world's UID, not null
 * @param x       X in blocks
 * @param y       Y in blocks
 * @param z       Z in blocks
 * @param yaw     rotation around the vertical axis in degrees, as in Bukkit's {@code Location}
 * @param pitch   up/down rotation in degrees, as in Bukkit's {@code Location}
 */
public record EntityPosition(UUID worldId, double x, double y, double z, float yaw, float pitch) {

    public EntityPosition {
        Objects.requireNonNull(worldId, "worldId cannot be null");
    }

    /**
     * A position with yaw and pitch 0.
     *
     * @param worldId the world's UID, not null
     * @param x       X in blocks
     * @param y       Y in blocks
     * @param z       Z in blocks
     * @return the position
     */
    public static EntityPosition of(UUID worldId, double x, double y, double z) {
        return new EntityPosition(worldId, x, y, z, 0.0f, 0.0f);
    }

    /**
     * Copies a Bukkit location, including its yaw and pitch.
     *
     * @param location the location, not null
     * @return the position
     * @throws NullPointerException if {@code location} or its world is null
     */
    public static EntityPosition fromLocation(Location location) {
        Objects.requireNonNull(location, "location cannot be null");
        World world = Objects.requireNonNull(location.getWorld(), "location world cannot be null");
        return new EntityPosition(world.getUID(), location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch());
    }

    /**
     * Whether this position is in the given world.
     *
     * @param otherWorldId a world UID
     * @return {@code true} if equal to {@link #worldId()}
     */
    public boolean sameWorld(UUID otherWorldId) {
        return worldId.equals(otherWorldId);
    }

    /**
     * Squared 3D distance in blocks to a point (world is not compared).
     *
     * @param ox X in blocks
     * @param oy Y in blocks
     * @param oz Z in blocks
     * @return the squared distance
     */
    public double distanceSquared(double ox, double oy, double oz) {
        double dx = x - ox;
        double dy = y - oy;
        double dz = z - oz;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * A copy at other coordinates, keeping world and rotation.
     *
     * @param nx X in blocks
     * @param ny Y in blocks
     * @param nz Z in blocks
     * @return the new position
     */
    public EntityPosition withPosition(double nx, double ny, double nz) {
        return new EntityPosition(worldId, nx, ny, nz, yaw, pitch);
    }

    /**
     * A copy translated by {@code (dx, dy, dz)}, keeping world and rotation.
     *
     * @param dx X offset in blocks
     * @param dy Y offset in blocks
     * @param dz Z offset in blocks
     * @return the offset position
     */
    public EntityPosition offset(double dx, double dy, double dz) {
        return new EntityPosition(worldId, x + dx, y + dy, z + dz, yaw, pitch);
    }

    /**
     * A copy with another rotation, keeping world and coordinates.
     *
     * @param nyaw   yaw in degrees
     * @param npitch pitch in degrees
     * @return the new position
     */
    public EntityPosition withRotation(float nyaw, float npitch) {
        return new EntityPosition(worldId, x, y, z, nyaw, npitch);
    }
}
