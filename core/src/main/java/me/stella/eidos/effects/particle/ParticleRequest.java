package me.stella.eidos.effects.particle;

import org.bukkit.Particle;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable particle emission specification; build it with {@code of(...)} and the {@code with...} copies.
 *
 * <p>Requests built through {@link #of(Particle, int)} and {@link #of(Particle, int, float, float, float, float)}
 * use the flags of vanilla gameplay particles: {@code overrideLimiter} and {@code alwaysShow} are both
 * {@code false}, so the particle is only sent to players within the normal particle distance and respects
 * each client's particle setting. Use {@link #forced()} and {@link #alwaysShown()} to opt out.
 *
 * <p>Every supported server version (1.21.4, 1.21.11 and 26.3) hands the two flags unchanged to
 * {@code ClientboundLevelParticlesPacket}, so they behave identically on all of them.
 *
 * @param particle        the particle type, never null
 * @param data            particle data required by {@link Particle#getDataType()}, otherwise null
 * @param dx              X spread (or X velocity when {@code count} is 0)
 * @param dy              Y spread (or Y velocity when {@code count} is 0)
 * @param dz              Z spread (or Z velocity when {@code count} is 0)
 * @param speed           particle speed, the "extra" value of the packet
 * @param count           number of particles; 0 makes the client treat the offsets as velocity
 * @param overrideLimiter vanilla "force" flag: the client renders the particle at long distance
 * @param alwaysShow      the client renders the particle even when its particle setting is "Minimal"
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

    /**
     * @throws NullPointerException if {@code particle} is null
     */
    public ParticleRequest {
        Objects.requireNonNull(particle, "particle cannot be null");
    }

    /**
     * Creates a request equal to Bukkit's {@code World.spawnParticle(particle, location, count)}:
     * zero offsets and speed {@code 1}, but with the vanilla limiter flags (both false).
     *
     * @param particle the particle type, not null
     * @param count    number of particles
     * @return a new request without data
     */
    public static ParticleRequest of(Particle particle, int count) {
        return of(particle, count, 0.0f, 0.0f, 0.0f, 1.0f);
    }

    /**
     * Creates a request with explicit spread and speed and the vanilla limiter flags (both false).
     *
     * @param particle the particle type, not null
     * @param count    number of particles
     * @param dx       X spread (X velocity when {@code count} is 0)
     * @param dy       Y spread (Y velocity when {@code count} is 0)
     * @param dz       Z spread (Z velocity when {@code count} is 0)
     * @param speed    particle speed
     * @return a new request without data
     */
    public static ParticleRequest of(Particle particle, int count, float dx, float dy, float dz, float speed) {
        return new ParticleRequest(particle, null, dx, dy, dz, speed, count, false, false);
    }

    /**
     * @param data particle data matching {@link Particle#getDataType()}
     * @return a copy carrying {@code data}
     */
    public ParticleRequest withData(@Nullable Object data) {
        return new ParticleRequest(particle, data, dx, dy, dz, speed, count, overrideLimiter, alwaysShow);
    }

    /**
     * @return a copy with {@code overrideLimiter} set: the vanilla "force" flag that lets clients render the
     * particle at long distance. Needed for ranges beyond the client's normal particle distance (32 blocks).
     */
    public ParticleRequest forced() {
        return new ParticleRequest(particle, data, dx, dy, dz, speed, count, true, alwaysShow);
    }

    /**
     * @return a copy with {@code alwaysShow} set: clients render the particle even when their particle
     * setting is "Minimal".
     */
    public ParticleRequest alwaysShown() {
        return new ParticleRequest(particle, data, dx, dy, dz, speed, count, overrideLimiter, true);
    }

    /**
     * @return whether the count is non-negative and the data matches {@link Particle#getDataType()};
     * invalid requests are dropped by the dispatcher
     */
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
