package me.stella.eidos.nms.common.contract;

import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.jetbrains.annotations.Nullable;

/**
 * Sound and particle packet constructors implemented per version.
 */
public interface EffectPackets {

    @Nullable
    Object sound(Sound sound, SoundCategory category,
                 double x, double y, double z, float volume, float pitch, long seed);

    /**
     * Returns {@code null} when {@code soundKey} is not a valid resource key.
     */
    @Nullable
    Object soundByKey(String soundKey, SoundCategory category,
                      double x, double y, double z, float volume, float pitch, long seed);

    @Nullable
    Object particle(Particle particle, @Nullable Object data, boolean overrideLimiter, boolean alwaysShow,
                    double x, double y, double z, float dx, float dy, float dz, float speed, int count);
}
