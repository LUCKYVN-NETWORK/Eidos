package me.stella.eidos.runtime.model;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable thread-safe world position and orientation snapshot.
 */
public record EntityPosition(UUID worldId, double x, double y, double z, float yaw, float pitch) {

    public EntityPosition {
        Objects.requireNonNull(worldId, "worldId cannot be null");
    }

    public static EntityPosition of(UUID worldId, double x, double y, double z) {
        return new EntityPosition(worldId, x, y, z, 0.0f, 0.0f);
    }

    public static EntityPosition fromLocation(Location location) {
        Objects.requireNonNull(location, "location cannot be null");
        World world = Objects.requireNonNull(location.getWorld(), "location world cannot be null");
        return new EntityPosition(world.getUID(), location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch());
    }

    public boolean sameWorld(UUID otherWorldId) {
        return worldId.equals(otherWorldId);
    }

    public double distanceSquared(double ox, double oy, double oz) {
        double dx = x - ox;
        double dy = y - oy;
        double dz = z - oz;
        return dx * dx + dy * dy + dz * dz;
    }

    public EntityPosition withPosition(double nx, double ny, double nz) {
        return new EntityPosition(worldId, nx, ny, nz, yaw, pitch);
    }

    public EntityPosition withRotation(float nyaw, float npitch) {
        return new EntityPosition(worldId, x, y, z, nyaw, npitch);
    }
}
