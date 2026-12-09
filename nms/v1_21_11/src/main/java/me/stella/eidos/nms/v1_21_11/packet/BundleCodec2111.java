package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.nms.common.contract.BundleCodec;
import me.stella.eidos.nms.common.contract.PacketKind;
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
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 1.21.11 bundle packets and packet classification.
 */
public final class BundleCodec2111 implements BundleCodec {

    @Override
    @SuppressWarnings("unchecked")
    public Object bundle(List<Object> packets) {
        return new ClientboundBundlePacket((Iterable<Packet<? super ClientGamePacketListener>>) (Iterable<?>) packets);
    }

    @Override
    @Nullable
    public Iterable<?> unbundle(Object packet) {
        return packet instanceof ClientboundBundlePacket bundle ? bundle.subPackets() : null;
    }

    @Override
    public PacketKind kind(Object packet) {
        if (packet instanceof ClientboundBundlePacket) return PacketKind.BUNDLE;
        if (packet instanceof ClientboundSetEntityDataPacket) return PacketKind.METADATA;
        if (packet instanceof ClientboundMoveEntityPacket) return PacketKind.RELATIVE_MOVE;
        if (packet instanceof ClientboundRotateHeadPacket) return PacketKind.HEAD_ROTATION;
        if (packet instanceof ClientboundEntityPositionSyncPacket) return PacketKind.POSITION_SYNC;
        if (packet instanceof ClientboundAddEntityPacket) return PacketKind.ADD_ENTITY;
        if (packet instanceof ClientboundRemoveEntitiesPacket) return PacketKind.REMOVE_ENTITIES;
        if (packet instanceof ClientboundSetEntityMotionPacket) return PacketKind.MOTION;
        if (packet instanceof ClientboundSetPassengersPacket) return PacketKind.PASSENGERS;
        if (packet instanceof ClientboundSetEquipmentPacket) return PacketKind.EQUIPMENT;
        if (packet instanceof ClientboundUpdateAttributesPacket) return PacketKind.ATTRIBUTES;
        if (packet instanceof ClientboundSoundPacket) return PacketKind.SOUND;
        if (packet instanceof ClientboundLevelParticlesPacket) return PacketKind.PARTICLE;
        if (packet instanceof ClientboundSetActionBarTextPacket
                || packet instanceof ClientboundSetTitleTextPacket
                || packet instanceof ClientboundSetSubtitleTextPacket) return PacketKind.HUD_TEXT;
        if (packet instanceof ClientboundBossEventPacket) return PacketKind.BOSS_BAR;
        if (packet instanceof ClientboundInitializeBorderPacket) return PacketKind.WORLD_BORDER;
        if (packet instanceof ClientboundBlockUpdatePacket) return PacketKind.BLOCK_UPDATE;
        return PacketKind.OTHER;
    }

    @Override
    public int metadataFieldCount(Object packet) {
        return packet instanceof ClientboundSetEntityDataPacket data ? data.packedItems().size() : 0;
    }
}
