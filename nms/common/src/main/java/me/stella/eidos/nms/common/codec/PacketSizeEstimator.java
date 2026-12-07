package me.stella.eidos.nms.common.codec;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.jetbrains.annotations.Nullable;

/**
 * Lightweight zero-allocation wire-byte estimator for NMS packets.
 */
public final class PacketSizeEstimator {

    private PacketSizeEstimator() {
    }

    public static int estimateBytes(@Nullable Object packet) {
        if (packet == null) {
            return 0;
        }
        if (packet instanceof ClientboundBundlePacket bundle) {
            int sum = 8;
            for (Packet<? super ClientGamePacketListener> inner : bundle.subPackets()) {
                sum += estimateBytes(inner);
            }
            return sum;
        }
        if (packet instanceof ClientboundSetEntityDataPacket dataPacket) {
            return 16 + (dataPacket.packedItems().size() * 14);
        }
        if (packet instanceof ClientboundAddEntityPacket) {
            return 56;
        }
        if (packet instanceof ClientboundEntityPositionSyncPacket) {
            return 48;
        }
        if (packet instanceof ClientboundMoveEntityPacket || packet instanceof ClientboundRotateHeadPacket) {
            return 16;
        }
        if (packet instanceof ClientboundLevelParticlesPacket) {
            return 56;
        }
        if (packet instanceof ClientboundSoundPacket) {
            return 40;
        }
        if (packet instanceof ClientboundRemoveEntitiesPacket || packet instanceof ClientboundBlockUpdatePacket) {
            return 24;
        }
        if (packet instanceof ClientboundSetActionBarTextPacket
                || packet instanceof ClientboundSetTitleTextPacket
                || packet instanceof ClientboundSetSubtitleTextPacket
                || packet instanceof ClientboundBossEventPacket) {
            return 72;
        }
        if (packet instanceof ClientboundInitializeBorderPacket) {
            return 64;
        }
        return 48;
    }
}
