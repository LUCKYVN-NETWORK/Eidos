package me.stella.eidos.effects.particle;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * A particle request pinned to a world position, for batches sent to chosen players.
 *
 * @param worldId world the position belongs to, not null
 * @param x       X coordinate
 * @param y       Y coordinate
 * @param z       Z coordinate
 * @param request what to emit, not null
 */
public record PositionedParticle(UUID worldId, double x, double y, double z, ParticleRequest request) {

    public PositionedParticle {
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
    }

    /**
     * Pins {@code request} to {@code location}.
     *
     * @param location the position, not null
     * @param request  what to emit, not null
     * @return the positioned request, or {@code null} when the location's world is not loaded; the dispatcher's
     * {@code dispenseTo} ignores null batch entries, so an unloaded world skips the effect silently
     */
    public static @Nullable PositionedParticle at(Location location, ParticleRequest request) {
        Objects.requireNonNull(location, "location cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        World world = location.getWorld();
        if (world == null) {
            return null;
        }
        return new PositionedParticle(world.getUID(), location.getX(), location.getY(), location.getZ(), request);
    }
}
