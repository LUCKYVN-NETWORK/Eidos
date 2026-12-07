package me.stella.eidos.nms.common.packet;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import io.papermc.paper.adventure.PaperAdventure;
import me.stella.eidos.nms.common.access.EntityMetadataAccessors;
import me.stella.eidos.nms.common.codec.NmsTypeConverter;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Material;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared Mojang-mapped entity packet factory and bounded bundle coalescer.
 */
public final class EntityPacketFactory {

    public interface TransformHooks {
        SynchedEntityData.DataValue<?> translation(float x, float y, float z);

        SynchedEntityData.DataValue<?> scale(float x, float y, float z);

        SynchedEntityData.DataValue<?> leftRotation(float x, float y, float z, float w);

        SynchedEntityData.DataValue<?> rightRotation(float x, float y, float z, float w);
    }

    private EntityPacketFactory() {
    }

    @SuppressWarnings("unchecked")
    public static List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        if (packets == null || packets.size() <= 1) {
            return packets == null ? List.of() : packets;
        }
        int limit = Math.max(1, Math.min(PlatformBridge.MAX_BUNDLE_PACKETS, maxPacketsPerBundle));
        List<Packet<? super ClientGamePacketListener>> flat = new ArrayList<>(packets.size() * 2);
        for (Object packet : packets) {
            if (packet instanceof ClientboundBundlePacket bundle) {
                bundle.subPackets().forEach(flat::add);
            } else if (packet != null) {
                flat.add((Packet<? super ClientGamePacketListener>) packet);
            }
        }
        return chunkBundles(flat, limit);
    }

    public static int packetCount(@Nullable List<Object> packets) {
        if (packets == null || packets.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < packets.size(); i++) {
            Object packet = packets.get(i);
            if (packet instanceof ClientboundBundlePacket bundle) {
                for (Packet<?> ignored : bundle.subPackets()) {
                    total++;
                }
            } else if (packet != null) {
                total++;
            }
        }
        return total;
    }

    public static List<Object> chunkBundles(List<Packet<? super ClientGamePacketListener>> packets, int maxPerBundle) {
        int size = packets.size();
        if (size == 0) {
            return List.of();
        }
        if (size == 1) {
            return List.of(packets.get(0));
        }
        if (size <= maxPerBundle) {
            return List.of(new ClientboundBundlePacket(packets));
        }
        int bundleCount = (size + maxPerBundle - 1) / maxPerBundle;
        List<Object> bundles = new ArrayList<>(bundleCount);
        for (int start = 0; start < size; start += maxPerBundle) {
            int end = Math.min(size, start + maxPerBundle);
            List<Packet<? super ClientGamePacketListener>> slice = packets.subList(start, end);
            bundles.add(slice.size() == 1 ? slice.get(0) : new ClientboundBundlePacket(new ArrayList<>(slice)));
        }
        return bundles;
    }

    public static Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                               double x, double y, double z, float yaw, float pitch) {
        return new ClientboundAddEntityPacket(
                entityId, entityUuid, x, y, z, pitch, yaw,
                NmsTypeConverter.mapEntityType(type), 0, Vec3.ZERO, 0.0
        );
    }

    public static Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return new ClientboundEntityPositionSyncPacket(
                entityId, new PositionMoveRotation(new Vec3(x, y, z), Vec3.ZERO, yaw, pitch), false
        );
    }

    public static Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                                  byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        if (hasPos && hasRot) {
            return new ClientboundMoveEntityPacket.PosRot(entityId, dx, dy, dz, yawByte, pitchByte, false);
        } else if (hasPos) {
            return new ClientboundMoveEntityPacket.Pos(entityId, dx, dy, dz, false);
        } else {
            return new ClientboundMoveEntityPacket.Rot(entityId, yawByte, pitchByte, false);
        }
    }

    public static Object createHeadRotationPacket(int entityId, float yaw) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(8));
        try {
            buf.writeVarInt(entityId);
            buf.writeByte((byte) Math.floor(yaw * 256.0f / 360.0f));
            return ClientboundRotateHeadPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    public static Object createRemoveEntitiesPacket(int[] entityIds) {
        return new ClientboundRemoveEntitiesPacket(entityIds);
    }

    public static Object createEntityMotionPacket(int entityId, double vx, double vy, double vz) {
        return new ClientboundSetEntityMotionPacket(entityId, new Vec3(vx, vy, vz));
    }

    public static List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state) {
        List<Object> packets = new ArrayList<>(5);
        packets.add(new ClientboundAddEntityPacket(
                entityId, uuid, pos.x(), pos.y(), pos.z(), pos.pitch(), pos.yaw(),
                EntityType.ARMOR_STAND, 0, Vec3.ZERO, 0.0
        ));
        packets.add(new ClientboundSetEntityDataPacket(entityId, buildArmorStandData(state)));
        if (Math.abs(state.scale() - 1.0d) > 1.0E-6) {
            packets.add(createArmorStandScalePacket(entityId, state.scale()));
        }
        if (state.passengers().length > 0) {
            packets.add(createPassengersPacket(entityId, state.passengers()));
        }
        if (!state.equipment().isEmpty()) {
            packets.add(createEquipmentPacket(entityId, state.equipment()));
        }
        return packets;
    }

    public static List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state) {
        List<Object> packets = new ArrayList<>(4);
        packets.add(new ClientboundSetEntityDataPacket(entityId, buildArmorStandData(state)));
        if (Math.abs(state.scale() - 1.0d) > 1.0E-6) {
            packets.add(createArmorStandScalePacket(entityId, state.scale()));
        }
        if (state.passengers().length > 0) {
            packets.add(createPassengersPacket(entityId, state.passengers()));
        }
        if (!state.equipment().isEmpty()) {
            packets.add(createEquipmentPacket(entityId, state.equipment()));
        }
        return packets;
    }

    public static Object createArmorStandScalePacket(int entityId, double scale) {
        var snapshot = new ClientboundUpdateAttributesPacket.AttributeSnapshot(
                Attributes.SCALE, scale, Collections.emptyList()
        );
        try {
            return EntityMetadataAccessors.ATTRIBUTE_PACKET_CONSTRUCTOR.newInstance(entityId, List.of(snapshot));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to construct ClientboundUpdateAttributesPacket", ex);
        }
    }

    public static Object createEquipmentPacket(int entityId, Map<EquipmentSlot, org.bukkit.inventory.ItemStack> equipment) {
        List<Pair<net.minecraft.world.entity.EquipmentSlot, ItemStack>> list = new ArrayList<>(equipment.size());
        for (Map.Entry<EquipmentSlot, org.bukkit.inventory.ItemStack> entry : equipment.entrySet()) {
            if (entry.getValue() != null) {
                list.add(new Pair<>(NmsTypeConverter.toNmsSlot(entry.getKey()), CraftItemStack.asNMSCopy(entry.getValue())));
            }
        }
        return new ClientboundSetEquipmentPacket(entityId, list);
    }

    public static Object createPassengersPacket(int entityId, int[] passengerIds) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                MinecraftServer.getServer().registryAccess()
        );
        try {
            buf.writeVarInt(entityId);
            buf.writeVarIntArray(passengerIds);
            return ClientboundSetPassengersPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    public static List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                                         Transform transform, DisplayAppearance appearance,
                                                         @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                                         @Nullable String blockData, @Nullable org.bukkit.inventory.ItemStack item,
                                                         int itemDisplayContext, int teleportDuration,
                                                         TransformHooks hooks) {
        List<Object> packets = new ArrayList<>(3);
        packets.add(new ClientboundAddEntityPacket(
                entityId, uuid, pos.x(), pos.y(), pos.z(), pos.pitch(), pos.yaw(),
                NmsTypeConverter.mapEntityType(type), 0, Vec3.ZERO, 0.0
        ));
        if (pos.yaw() != 0.0f || pos.pitch() != 0.0f) {
            packets.add(createPositionSyncPacket(entityId, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        }

        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(12);
        if (appearance.width() > 0.0f) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_WIDTH, appearance.width()));
        }
        if (appearance.height() > 0.0f) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_HEIGHT, appearance.height()));
        }
        if (teleportDuration > 0) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_POS_ROT_DURATION, teleportDuration));
        }
        if (transform.hasNonDefaultTranslation()) {
            data.add(hooks.translation(transform.tx(), transform.ty(), transform.tz()));
        }
        if (transform.hasNonDefaultScale()) {
            data.add(hooks.scale(transform.sx(), transform.sy(), transform.sz()));
        }
        if (transform.hasNonDefaultLeftRotation()) {
            data.add(hooks.leftRotation(transform.lrx(), transform.lry(), transform.lrz(), transform.lrw()));
        }
        if (transform.hasNonDefaultRightRotation()) {
            data.add(hooks.rightRotation(transform.rrx(), transform.rry(), transform.rrz(), transform.rrw()));
        }
        if (appearance.billboard() != DisplayAppearance.Billboard.FIXED) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_BILLBOARD, appearance.billboard().id()));
        }
        int brightness = appearance.packedBrightness();
        if (brightness != -1) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_BRIGHTNESS, brightness));
        }
        if (appearance.glowing()) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_FLAGS, (byte) 0x40));
        }
        if (appearance.glowColorRgb() != -1) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_GLOW_COLOR, appearance.glowColorRgb()));
        }
        if (appearance.shadowRadius() != 0.0f) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_SHADOW_RADIUS, appearance.shadowRadius()));
        }
        if (appearance.shadowStrength() != 1.0f) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength()));
        }
        if (appearance.viewRange() != 1.0f) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_VIEW_RANGE, appearance.viewRange()));
        }

        if (type == VirtualEntityType.TEXT_DISPLAY && text != null) {
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_TEXT, PaperAdventure.asVanilla(text.text())));
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_LINE_WIDTH, text.lineWidth()));
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_BACKGROUND, text.backgroundArgb()));
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_OPACITY, text.opacity()));
            data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_STYLE, text.styleFlags()));
        } else if (type == VirtualEntityType.BLOCK_DISPLAY) {
            BlockState state = NmsTypeConverter.resolveBlockState(blockMaterial, blockData);
            if (state != null) {
                data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.BLOCK_DISPLAY_STATE, state));
            }
        } else if (type == VirtualEntityType.ITEM_DISPLAY) {
            if (item != null) {
                data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ITEM_DISPLAY_STACK, CraftItemStack.asNMSCopy(item)));
            }
            data.add(itemDisplayContext == 8
                    ? EntityMetadataAccessors.ITEM_FIXED_DISPLAY
                    : SynchedEntityData.DataValue.create(EntityMetadataAccessors.ITEM_DISPLAY_CONTEXT,
                            ItemDisplayContext.BY_ID.apply(itemDisplayContext).getId()));
        }
        packets.add(new ClientboundSetEntityDataPacket(entityId, data));
        return packets;
    }

    @Nullable
    public static Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                                      Transform next, boolean startInterpolation,
                                                      TransformHooks hooks) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(6);
        if (startInterpolation) {
            data.add(EntityMetadataAccessors.INTERP_DELAY_ZERO);
        }
        if (previous == null || previous.interpolationDuration() != next.interpolationDuration()) {
            int dur = next.interpolationDuration();
            data.add(dur == 0
                    ? EntityMetadataAccessors.INTERP_DURATION_ZERO
                    : SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_INTERP_DURATION, dur));
        }
        if (previous == null || !next.sameTranslation(previous)) {
            data.add(hooks.translation(next.tx(), next.ty(), next.tz()));
        }
        if (previous == null || !next.sameScale(previous)) {
            data.add(hooks.scale(next.sx(), next.sy(), next.sz()));
        }
        if (previous == null || !next.sameLeftRotation(previous)) {
            data.add(hooks.leftRotation(next.lrx(), next.lry(), next.lrz(), next.lrw()));
        }
        if (previous == null || !next.sameRightRotation(previous)) {
            data.add(hooks.rightRotation(next.rrx(), next.rry(), next.rrz(), next.rrw()));
        }
        return data.isEmpty() ? null : new ClientboundSetEntityDataPacket(entityId, data);
    }

    public static Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance, int interpolationDuration) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(9);
        if (interpolationDuration > 0) {
            data.add(EntityMetadataAccessors.INTERP_DELAY_ZERO);
        }
        data.add(interpolationDuration > 0
                ? SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_INTERP_DURATION, interpolationDuration)
                : EntityMetadataAccessors.INTERP_DURATION_ZERO);
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_BILLBOARD, appearance.billboard().id()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_BRIGHTNESS, appearance.packedBrightness()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_FLAGS, (byte) (appearance.glowing() ? 0x40 : 0)));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_GLOW_COLOR, appearance.glowColorRgb()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_SHADOW_RADIUS, appearance.shadowRadius()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.DISPLAY_VIEW_RANGE, appearance.viewRange()));
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    public static Object createDisplayTextPacket(int entityId, TextAppearance text) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(5);
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_TEXT, PaperAdventure.asVanilla(text.text())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_LINE_WIDTH, text.lineWidth()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_BACKGROUND, text.backgroundArgb()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_OPACITY, text.opacity()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.TEXT_DISPLAY_STYLE, text.styleFlags()));
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    public static List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                                            org.bukkit.inventory.ItemStack item, boolean gravity) {
        List<Object> packets = new ArrayList<>(3);
        packets.add(new ClientboundAddEntityPacket(
                entityId, uuid, pos.x(), pos.y(), pos.z(), pos.pitch(), pos.yaw(),
                EntityType.ITEM, 0, Vec3.ZERO, 0.0
        ));
        packets.add(createItemEntityMetadataPacket(entityId, item, gravity));
        packets.add(new ClientboundSetEntityMotionPacket(entityId, Vec3.ZERO));
        return packets;
    }

    public static Object createItemEntityMetadataPacket(int entityId, org.bukkit.inventory.ItemStack item, boolean gravity) {
        List<SynchedEntityData.DataValue<?>> data = List.of(
                SynchedEntityData.DataValue.create(EntityMetadataAccessors.ITEM_ENTITY_STACK, CraftItemStack.asNMSCopy(item)),
                SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_NO_GRAVITY, !gravity)
        );
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    private static List<SynchedEntityData.DataValue<?>> buildArmorStandData(ArmorStandState state) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(11);
        byte entityFlags = state.invisible() ? (byte) 0x20 : (byte) 0x00;
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_FLAGS, entityFlags));
        Optional<Component> name = state.customName() == null
                ? Optional.empty()
                : Optional.of(PaperAdventure.asVanilla(state.customName()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_CUSTOM_NAME, name));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_CUSTOM_NAME_VISIBLE, state.customNameVisible()));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ENTITY_NO_GRAVITY, state.noGravity()));

        byte standFlags = 0;
        if (state.small()) standFlags |= 0x01;
        if (state.arms()) standFlags |= 0x04;
        if (state.noBasePlate()) standFlags |= 0x08;
        if (state.marker()) standFlags |= 0x10;
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_FLAGS, standFlags));

        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_HEAD, NmsTypeConverter.toRotations(state.headPose())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_BODY, NmsTypeConverter.toRotations(state.bodyPose())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_LEFT_ARM, NmsTypeConverter.toRotations(state.leftArmPose())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_RIGHT_ARM, NmsTypeConverter.toRotations(state.rightArmPose())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_LEFT_LEG, NmsTypeConverter.toRotations(state.leftLegPose())));
        data.add(SynchedEntityData.DataValue.create(EntityMetadataAccessors.ARMOR_STAND_RIGHT_LEG, NmsTypeConverter.toRotations(state.rightLegPose())));
        return data;
    }
}
