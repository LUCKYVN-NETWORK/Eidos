package me.stella.eidos.effects.particle;

import org.bukkit.Location;

import java.util.Objects;
import java.util.UUID;

/**
 * Positioned particle request for targeted multi-point particle batches.
 */
public record PositionedParticle(UUID worldId, double x, double y, double z, ParticleRequest request) {

    public PositionedParticle {
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
    }

    public PositionedParticle(Location location, ParticleRequest request) {
        this(
                Objects.requireNonNull(Objects.requireNonNull(location, "location").getWorld(), "world").getUID(),
                location.getX(),
                location.getY(),
                location.getZ(),
                request
        );
    }
}
