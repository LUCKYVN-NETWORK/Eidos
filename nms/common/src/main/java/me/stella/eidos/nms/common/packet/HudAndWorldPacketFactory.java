package me.stella.eidos.nms.common.packet;

import io.netty.buffer.Unpooled;
import io.papermc.paper.adventure.PaperAdventure;
import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.codec.NmsTypeConverter;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftParticle;
import org.bukkit.craftbukkit.CraftSound;
import org.bukkit.craftbukkit.CraftWorld;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared Mojang-mapped packet factory for HUD overlays, WorldBorder tinting, fake blocks,
 * render/simulation distance, and audio/particle packets.
 */
public final class HudAndWorldPacketFactory {

    private static final class PacketBossEvent extends BossEvent {
        private PacketBossEvent(UUID id, net.minecraft.network.chat.Component name,
                                BossBarColor color, BossBarOverlay overlay) {
            super(id, name, color, overlay);
        }
    }

    private HudAndWorldPacketFactory() {
    }

    public static Object createActionBarPacket(@Nullable Component text) {
        return new ClientboundSetActionBarTextPacket(PaperAdventure.asVanilla(text == null ? Component.empty() : text));
    }

    public static List<Object> createTitlePackets(@Nullable Title title) {
        if (title == null) {
            return List.of();
        }
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>(3);
        Title.Times times = title.times();
        if (times != null) {
            packets.add(new ClientboundSetTitlesAnimationPacket(
                    toTicks(times.fadeIn().toMillis()),
                    toTicks(times.stay().toMillis()),
                    toTicks(times.fadeOut().toMillis())
            ));
        }
        packets.add(new ClientboundSetSubtitleTextPacket(PaperAdventure.asVanilla(title.subtitle())));
        packets.add(new ClientboundSetTitleTextPacket(PaperAdventure.asVanilla(title.title())));
        return EntityPacketFactory.chunkBundles(packets, 3);
    }

    public static Object createClearTitlePacket(boolean resetTimes) {
        return new ClientboundClearTitlesPacket(resetTimes);
    }

    @Nullable
    public static Object createBossBarPacket(@Nullable BossBarPatch patch) {
        if (patch == null) {
            return null;
        }
        if (patch.operation() == BossBarPatch.Operation.REMOVE) {
            return ClientboundBossEventPacket.createRemovePacket(patch.id());
        }
        PacketBossEvent event = new PacketBossEvent(
                patch.id(),
                PaperAdventure.asVanilla(patch.name()),
                PaperAdventure.asVanilla(patch.color()),
                PaperAdventure.asVanilla(patch.overlay())
        );
        event.setProgress(patch.progress());
        event.setDarkenScreen(patch.flags().contains(BossBar.Flag.DARKEN_SCREEN));
        event.setPlayBossMusic(patch.flags().contains(BossBar.Flag.PLAY_BOSS_MUSIC));
        event.setCreateWorldFog(patch.flags().contains(BossBar.Flag.CREATE_WORLD_FOG));
        return switch (patch.operation()) {
            case ADD -> ClientboundBossEventPacket.createAddPacket(event);
            case REMOVE -> ClientboundBossEventPacket.createRemovePacket(patch.id());
            case UPDATE_PROGRESS -> ClientboundBossEventPacket.createUpdateProgressPacket(event);
            case UPDATE_NAME -> ClientboundBossEventPacket.createUpdateNamePacket(event);
            case UPDATE_STYLE -> ClientboundBossEventPacket.createUpdateStylePacket(event);
            case UPDATE_PROPERTIES -> ClientboundBossEventPacket.createUpdatePropertiesPacket(event);
        };
    }

    public static Object createScreenTintPacket(double centerX, double centerZ, int intensity) {
        int clamped = Math.max(0, Math.min(10, intensity));
        double size = 20_000_000.0d;
        int warningBlocks = (int) (size * (clamped / 10.0d));
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(64));
        try {
            buf.writeDouble(centerX);
            buf.writeDouble(centerZ);
            buf.writeDouble(size);
            buf.writeDouble(size);
            buf.writeVarLong(0L);
            buf.writeVarInt(29_999_984);
            buf.writeVarInt(warningBlocks);
            buf.writeVarInt(15);
            return ClientboundInitializeBorderPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    @Nullable
    public static Object createBorderRevertPacket(@Nullable World world) {
        if (world == null) {
            return null;
        }
        WorldBorder authentic = ((CraftWorld) world).getHandle().getWorldBorder();
        return new ClientboundInitializeBorderPacket(authentic);
    }

    @Nullable
    public static Object createFakeBlockPacket(int x, int y, int z, Material material, @Nullable String blockData) {
        BlockState state = NmsTypeConverter.resolveBlockState(material, blockData);
        if (state == null) {
            return null;
        }
        return new ClientboundBlockUpdatePacket(new BlockPos(x, y, z), state);
    }

    public static Object createChunkRenderDistancePacket(int viewDistance) {
        return new ClientboundSetChunkCacheRadiusPacket(Math.max(2, Math.min(32, viewDistance)));
    }

    public static Object createSimulationDistancePacket(int simulationDistance) {
        return new ClientboundSetSimulationDistancePacket(Math.max(2, Math.min(32, simulationDistance)));
    }

    @Nullable
    public static Path dimensionPath(@Nullable World world) {
        if (world == null) {
            return null;
        }
        ServerLevel level = ((CraftWorld) world).getHandle();
        return level.levelStorageAccess.getDimensionPath(level.dimension()).toAbsolutePath();
    }

    public static Object createSoundPacket(Sound sound, SoundCategory category,
                                           double x, double y, double z,
                                           float volume, float pitch, long seed) {
        Holder<SoundEvent> holder = CraftSound.bukkitToMinecraftHolder(sound);
        return new ClientboundSoundPacket(holder, NmsTypeConverter.mapSoundSource(category), x, y, z, volume, pitch, seed);
    }

    public static Object createParticlePacket(Particle particle, @Nullable Object data,
                                              boolean overrideLimiter, boolean alwaysShow,
                                              double x, double y, double z,
                                              float dx, float dy, float dz,
                                              float speed, int count) {
        ParticleOptions nmsParticle = CraftParticle.createParticleParam(particle, data);
        return new ClientboundLevelParticlesPacket(
                nmsParticle, overrideLimiter, alwaysShow, x, y, z, dx, dy, dz, speed, count
        );
    }

    private static int toTicks(long millis) {
        return (int) Math.max(0L, millis / 50L);
    }
}
