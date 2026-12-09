package me.stella.eidos.nms.v1_21_4.packet;

import me.stella.eidos.nms.common.contract.EffectPackets;
import me.stella.eidos.nms.v1_21_4.codec.Types2104;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.craftbukkit.CraftParticle;
import org.bukkit.craftbukkit.CraftSound;
import org.jetbrains.annotations.Nullable;

/**
 * 1.21.4 sound and particle packets. Resource keys are {@code ResourceLocation} on this version.
 */
public final class EffectPackets2104 implements EffectPackets {

    @Override
    public Object sound(Sound sound, SoundCategory category,
                        double x, double y, double z, float volume, float pitch, long seed) {
        Holder<SoundEvent> holder = CraftSound.bukkitToMinecraftHolder(sound);
        return new ClientboundSoundPacket(holder, Types2104.soundSource(category), x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public Object soundByKey(String soundKey, SoundCategory category,
                             double x, double y, double z, float volume, float pitch, long seed) {
        ResourceLocation location = ResourceLocation.tryParse(soundKey);
        if (location == null) {
            return null;
        }
        Holder<SoundEvent> holder = Holder.direct(SoundEvent.createVariableRangeEvent(location));
        return new ClientboundSoundPacket(holder, Types2104.soundSource(category), x, y, z, volume, pitch, seed);
    }

    @Override
    public Object particle(Particle particle, @Nullable Object data, boolean overrideLimiter, boolean alwaysShow,
                           double x, double y, double z, float dx, float dy, float dz, float speed, int count) {
        ParticleOptions options = CraftParticle.createParticleParam(particle, data);
        return new ClientboundLevelParticlesPacket(
                options, overrideLimiter, alwaysShow, x, y, z, dx, dy, dz, speed, count);
    }
}
