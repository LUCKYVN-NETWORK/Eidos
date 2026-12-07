package me.stella.eidos.effects.particle;

import org.bukkit.Particle;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable particle emission specification.
 */
public record ParticleRequest(
        Particle particle,
        @Nullable Object data,
        float dx,
        float dy,
        float dz,
        float speed,
        int count,
        boolean overrideLimiter,
        boolean alwaysShow
) {

    public ParticleRequest {
        Objects.requireNonNull(particle, "particle cannot be null");
    }

    public ParticleRequest(Particle particle, float dx, float dy, float dz, float speed, int count) {
        this(particle, null, dx, dy, dz, speed, count, true, true);
    }

    public ParticleRequest(Particle particle, @Nullable Object data,
                           float dx, float dy, float dz, float speed, int count) {
        this(particle, data, dx, dy, dz, speed, count, true, true);
    }

    public boolean isValid() {
        if (count < 0) {
            return false;
        }
        Class<?> dataType = particle.getDataType();
        if (dataType != Void.class) {
            return data != null && dataType.isInstance(data);
        }
        return true;
    }
}
