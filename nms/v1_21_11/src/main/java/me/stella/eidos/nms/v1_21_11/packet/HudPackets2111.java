package me.stella.eidos.nms.v1_21_11.packet;

import io.netty.buffer.Unpooled;
import io.papermc.paper.adventure.PaperAdventure;
import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.contract.HudPackets;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.world.BossEvent;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 1.21.11 HUD and world-border packets.
 */
public final class HudPackets2111 implements HudPackets {

    private static final int ABSOLUTE_MAX_BORDER_SIZE = 29_999_984;

    private static final class PacketBossEvent extends BossEvent {
        private PacketBossEvent(UUID id, net.minecraft.network.chat.Component name,
                                BossBarColor color, BossBarOverlay overlay) {
            super(id, name, color, overlay);
        }
    }

    @Override
    public Object actionBar(Component text) {
        return new ClientboundSetActionBarTextPacket(PaperAdventure.asVanilla(text));
    }

    @Override
    public Object titleTimes(int fadeInTicks, int stayTicks, int fadeOutTicks) {
        return new ClientboundSetTitlesAnimationPacket(fadeInTicks, stayTicks, fadeOutTicks);
    }

    @Override
    public Object subtitle(Component text) {
        return new ClientboundSetSubtitleTextPacket(PaperAdventure.asVanilla(text));
    }

    @Override
    public Object title(Component text) {
        return new ClientboundSetTitleTextPacket(PaperAdventure.asVanilla(text));
    }

    @Override
    public Object clearTitles(boolean resetTimes) {
        return new ClientboundClearTitlesPacket(resetTimes);
    }

    @Override
    public Object bossBar(BossBarPatch patch) {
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

    @Override
    public Object initializeBorder(double centerX, double centerZ, double size, int warningBlocks, int warningTime) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(64));
        try {
            buf.writeDouble(centerX);
            buf.writeDouble(centerZ);
            buf.writeDouble(size);
            buf.writeDouble(size);
            buf.writeVarLong(0L);
            buf.writeVarInt(ABSOLUTE_MAX_BORDER_SIZE);
            buf.writeVarInt(warningBlocks);
            buf.writeVarInt(warningTime);
            return ClientboundInitializeBorderPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    @Override
    @Nullable
    public Object restoreBorder(World world) {
        return new ClientboundInitializeBorderPacket(((CraftWorld) world).getHandle().getWorldBorder());
    }
}
