package me.stella.eidos.nms.common;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import io.papermc.paper.adventure.PaperAdventure;
import me.stella.eidos.platform.PlatformBridge;
import me.stella.eidos.runtime.ArmorStandState;
import me.stella.eidos.runtime.DisplayAppearance;
import me.stella.eidos.runtime.EntityPosition;
import me.stella.eidos.runtime.TextAppearance;
import me.stella.eidos.runtime.Transform;
import me.stella.eidos.runtime.VirtualEntityType;
import net.minecraft.core.Holder;
import net.minecraft.core.Rotations;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.craftbukkit.CraftParticle;
import org.bukkit.craftbukkit.CraftSound;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared Mojang-mapped 1.21.x {@link PlatformBridge} implementation.
 * Version-divergent JOML accessor types and resource key factories are isolated into protected hooks.
 */
public abstract class AbstractPaper21Bridge implements PlatformBridge {

    private static final int MAX_CACHE_ENTRIES = 1024;
    private static final AtomicInteger FALLBACK_ENTITY_COUNTER = new AtomicInteger(Integer.MAX_VALUE - 16_000_000);
    private static final @Nullable AtomicInteger NMS_ENTITY_COUNTER = resolveNmsEntityCounter();

    private static final ConcurrentHashMap<Material, BlockState> BLOCK_STATE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BlockState> BLOCK_DATA_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Material, ItemStack> ITEM_STACK_CACHE = new ConcurrentHashMap<>();

    // Entity base accessors
    private static final EntityDataAccessor<Byte> ENTITY_FLAGS =
            privateDataAccessor(Entity.class, "DATA_SHARED_FLAGS_ID");
    private static final EntityDataAccessor<Optional<Component>> ENTITY_CUSTOM_NAME =
            privateDataAccessor(Entity.class, "DATA_CUSTOM_NAME");
    private static final EntityDataAccessor<Boolean> ENTITY_CUSTOM_NAME_VISIBLE =
            privateDataAccessor(Entity.class, "DATA_CUSTOM_NAME_VISIBLE");
    private static final EntityDataAccessor<Boolean> ENTITY_NO_GRAVITY =
            privateDataAccessor(Entity.class, "DATA_NO_GRAVITY");

    // ArmorStand accessors
    private static final EntityDataAccessor<Byte> ARMOR_STAND_FLAGS =
            privateDataAccessor(ArmorStand.class, "DATA_CLIENT_FLAGS");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_HEAD =
            privateDataAccessor(ArmorStand.class, "DATA_HEAD_POSE");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_BODY =
            privateDataAccessor(ArmorStand.class, "DATA_BODY_POSE");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_LEFT_ARM =
            privateDataAccessor(ArmorStand.class, "DATA_LEFT_ARM_POSE");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_RIGHT_ARM =
            privateDataAccessor(ArmorStand.class, "DATA_RIGHT_ARM_POSE");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_LEFT_LEG =
            privateDataAccessor(ArmorStand.class, "DATA_LEFT_LEG_POSE");
    private static final EntityDataAccessor<Rotations> ARMOR_STAND_RIGHT_LEG =
            privateDataAccessor(ArmorStand.class, "DATA_RIGHT_LEG_POSE");

    // Display accessors (non-JOML)
    private static final EntityDataAccessor<Integer> DISPLAY_INTERP_START =
            privateDataAccessor(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS_ID");
    private static final EntityDataAccessor<Integer> DISPLAY_INTERP_DURATION =
            privateDataAccessor(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_DURATION_ID");
    private static final EntityDataAccessor<Integer> DISPLAY_POS_ROT_DURATION =
            privateDataAccessor(Display.class, "DATA_POS_ROT_INTERPOLATION_DURATION_ID");
    private static final EntityDataAccessor<Byte> DISPLAY_BILLBOARD =
            privateDataAccessor(Display.class, "DATA_BILLBOARD_RENDER_CONSTRAINTS_ID");
    private static final EntityDataAccessor<Integer> DISPLAY_BRIGHTNESS =
            privateDataAccessor(Display.class, "DATA_BRIGHTNESS_OVERRIDE_ID");
    private static final EntityDataAccessor<Float> DISPLAY_VIEW_RANGE =
            privateDataAccessor(Display.class, "DATA_VIEW_RANGE_ID");
    private static final EntityDataAccessor<Float> DISPLAY_SHADOW_RADIUS =
            privateDataAccessor(Display.class, "DATA_SHADOW_RADIUS_ID");
    private static final EntityDataAccessor<Float> DISPLAY_SHADOW_STRENGTH =
            privateDataAccessor(Display.class, "DATA_SHADOW_STRENGTH_ID");
    private static final EntityDataAccessor<Float> DISPLAY_WIDTH =
            privateDataAccessor(Display.class, "DATA_WIDTH_ID");
    private static final EntityDataAccessor<Float> DISPLAY_HEIGHT =
            privateDataAccessor(Display.class, "DATA_HEIGHT_ID");
    private static final EntityDataAccessor<Integer> DISPLAY_GLOW_COLOR =
            privateDataAccessor(Display.class, "DATA_GLOW_COLOR_OVERRIDE_ID");

    private static final EntityDataAccessor<BlockState> BLOCK_DISPLAY_STATE =
            privateDataAccessor(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID");
    private static final EntityDataAccessor<ItemStack> ITEM_DISPLAY_STACK =
            privateDataAccessor(Display.ItemDisplay.class, "DATA_ITEM_STACK_ID");
    private static final EntityDataAccessor<Byte> ITEM_DISPLAY_CONTEXT =
            privateDataAccessor(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID");

    private static final EntityDataAccessor<Component> TEXT_DISPLAY_TEXT =
            privateDataAccessor(Display.TextDisplay.class, "DATA_TEXT_ID");
    private static final EntityDataAccessor<Integer> TEXT_DISPLAY_LINE_WIDTH =
            privateDataAccessor(Display.TextDisplay.class, "DATA_LINE_WIDTH_ID");
    private static final EntityDataAccessor<Integer> TEXT_DISPLAY_BACKGROUND =
            privateDataAccessor(Display.TextDisplay.class, "DATA_BACKGROUND_COLOR_ID");
    private static final EntityDataAccessor<Byte> TEXT_DISPLAY_OPACITY =
            privateDataAccessor(Display.TextDisplay.class, "DATA_TEXT_OPACITY_ID");
    private static final EntityDataAccessor<Byte> TEXT_DISPLAY_STYLE =
            privateDataAccessor(Display.TextDisplay.class, "DATA_STYLE_FLAGS_ID");

    // ItemEntity accessor
    private static final EntityDataAccessor<ItemStack> ITEM_ENTITY_STACK =
            privateDataAccessor(ItemEntity.class, "DATA_ITEM");

    private static final SynchedEntityData.DataValue<Integer> INTERP_DELAY_ZERO =
            SynchedEntityData.DataValue.create(DISPLAY_INTERP_START, 0);
    private static final SynchedEntityData.DataValue<Integer> INTERP_DURATION_ZERO =
            SynchedEntityData.DataValue.create(DISPLAY_INTERP_DURATION, 0);
    private static final SynchedEntityData.DataValue<Byte> ITEM_FIXED_DISPLAY =
            SynchedEntityData.DataValue.create(ITEM_DISPLAY_CONTEXT, ItemDisplayContext.FIXED.getId());

    private static final Constructor<ClientboundUpdateAttributesPacket> ATTRIBUTE_PACKET_CONSTRUCTOR;
    private static final @Nullable Field CONNECTION_FIELD = resolveField(ServerCommonPacketListenerImpl.class, "connection");
    private static final @Nullable Field CHANNEL_FIELD = resolveChannelField();
    private static final @Nullable Method CHANNEL_IS_WRITABLE = resolveChannelWritableMethod();

    static {
        try {
            ATTRIBUTE_PACKET_CONSTRUCTOR = ClientboundUpdateAttributesPacket.class.getDeclaredConstructor(int.class, List.class);
            ATTRIBUTE_PACKET_CONSTRUCTOR.setAccessible(true);
        } catch (NoSuchMethodException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @Override
    public void verifyCompatibility() {
        // Triggering this method ensures static field initialization succeeded cleanly.
        if (ENTITY_FLAGS == null) {
            throw new IllegalStateException("EntityDataAccessors failed to initialize");
        }
    }

    @Override
    public int nextEntityId() {
        if (NMS_ENTITY_COUNTER != null) {
            return NMS_ENTITY_COUNTER.incrementAndGet();
        }
        return FALLBACK_ENTITY_COUNTER.getAndDecrement();
    }

    @Override
    @Nullable
    public Object resolveConnectionHandle(Player viewer) {
        return viewer == null ? null : ((CraftPlayer) viewer).getHandle().connection;
    }

    @Override
    public boolean isHandleConnected(@Nullable Object handle) {
        return handle instanceof ServerCommonPacketListenerImpl conn && !conn.processedDisconnect;
    }

    @Override
    public boolean isHandleWritable(@Nullable Object handle) {
        if (!(handle instanceof ServerCommonPacketListenerImpl conn) || conn.processedDisconnect) {
            return false;
        }
        if (CONNECTION_FIELD == null || CHANNEL_FIELD == null || CHANNEL_IS_WRITABLE == null) {
            return true;
        }
        try {
            Object nmsConn = CONNECTION_FIELD.get(conn);
            if (nmsConn == null) {
                return false;
            }
            Object channel = CHANNEL_FIELD.get(nmsConn);
            if (channel == null) {
                return false;
            }
            return Boolean.TRUE.equals(CHANNEL_IS_WRITABLE.invoke(channel));
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public int estimatePacketBytes(@Nullable Object packet) {
        if (packet == null) {
            return 0;
        }
        if (packet instanceof ClientboundBundlePacket bundle) {
            int sum = 8;
            for (Packet<? super ClientGamePacketListener> inner : bundle.subPackets()) {
                sum += estimatePacketBytes(inner);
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
        if (packet instanceof ClientboundMoveEntityPacket) {
            return 16;
        }
        if (packet instanceof ClientboundLevelParticlesPacket) {
            return 56;
        }
        if (packet instanceof ClientboundSoundPacket) {
            return 40;
        }
        if (packet instanceof ClientboundRemoveEntitiesPacket) {
            return 24;
        }
        return 48;
    }

    @Override
    public void sendPacket(Player viewer, Object packet) {
        if (packet != null && viewer != null && viewer.isOnline()) {
            ((CraftPlayer) viewer).getHandle().connection.send((Packet<?>) packet);
        }
    }

    @Override
    public void sendPacketToHandle(@Nullable Object handle, Object packet) {
        if (packet != null && handle instanceof ServerCommonPacketListenerImpl conn && !conn.processedDisconnect) {
            conn.send((Packet<?>) packet);
        }
    }

    @Override
    public List<Object> coalesce(List<Object> packets) {
        return coalesceBounded(packets, MAX_BUNDLE_PACKETS);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        if (packets == null || packets.size() <= 1) {
            return packets == null ? List.of() : packets;
        }
        int limit = Math.max(1, Math.min(MAX_BUNDLE_PACKETS, maxPacketsPerBundle));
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

    @Override
    public Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                        double x, double y, double z, float yaw, float pitch) {
        return new ClientboundAddEntityPacket(
                entityId, entityUuid, x, y, z, pitch, yaw, mapEntityType(type), 0, Vec3.ZERO, 0.0
        );
    }

    @Override
    public Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return new ClientboundEntityPositionSyncPacket(
                entityId, new PositionMoveRotation(new Vec3(x, y, z), Vec3.ZERO, yaw, pitch), false
        );
    }

    @Override
    public Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                           byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        if (hasPos && hasRot) {
            return new ClientboundMoveEntityPacket.PosRot(entityId, dx, dy, dz, yawByte, pitchByte, false);
        } else if (hasPos) {
            return new ClientboundMoveEntityPacket.Pos(entityId, dx, dy, dz, false);
        } else {
            return new ClientboundMoveEntityPacket.Rot(entityId, yawByte, pitchByte, false);
        }
    }

    @Override
    public Object createRemoveEntitiesPacket(int[] entityIds) {
        return new ClientboundRemoveEntitiesPacket(entityIds);
    }

    @Override
    public Object createEntityMotionPacket(int entityId, double vx, double vy, double vz) {
        return new ClientboundSetEntityMotionPacket(entityId, new Vec3(vx, vy, vz));
    }

    @Override
    public List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state) {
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

    @Override
    public List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state) {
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

    @Override
    public Object createArmorStandScalePacket(int entityId, double scale) {
        var snapshot = new ClientboundUpdateAttributesPacket.AttributeSnapshot(
                Attributes.SCALE, scale, Collections.emptyList()
        );
        try {
            return ATTRIBUTE_PACKET_CONSTRUCTOR.newInstance(entityId, List.of(snapshot));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to construct ClientboundUpdateAttributesPacket", ex);
        }
    }

    @Override
    public Object createEquipmentPacket(int entityId, Map<EquipmentSlot, org.bukkit.inventory.ItemStack> equipment) {
        List<Pair<net.minecraft.world.entity.EquipmentSlot, ItemStack>> list = new ArrayList<>(equipment.size());
        for (Map.Entry<EquipmentSlot, org.bukkit.inventory.ItemStack> entry : equipment.entrySet()) {
            if (entry.getValue() != null) {
                list.add(new Pair<>(toNmsSlot(entry.getKey()), CraftItemStack.asNMSCopy(entry.getValue())));
            }
        }
        return new ClientboundSetEquipmentPacket(entityId, list);
    }

    @Override
    public Object createPassengersPacket(int entityId, int[] passengerIds) {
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

    @Override
    public List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                                  Transform transform, DisplayAppearance appearance,
                                                  @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                                  @Nullable String blockData, @Nullable org.bukkit.inventory.ItemStack item,
                                                  int itemDisplayContext, int teleportDuration) {
        List<Object> packets = new ArrayList<>(3);
        packets.add(new ClientboundAddEntityPacket(
                entityId, uuid, pos.x(), pos.y(), pos.z(), pos.pitch(), pos.yaw(),
                mapEntityType(type), 0, Vec3.ZERO, 0.0
        ));
        if (pos.yaw() != 0.0f || pos.pitch() != 0.0f) {
            packets.add(createPositionSyncPacket(entityId, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        }

        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(12);
        if (appearance.width() > 0.0f) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_WIDTH, appearance.width()));
        }
        if (appearance.height() > 0.0f) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_HEIGHT, appearance.height()));
        }
        if (teleportDuration > 0) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_POS_ROT_DURATION, teleportDuration));
        }
        if (transform.hasNonDefaultTranslation()) {
            data.add(translationDataValue(transform.tx(), transform.ty(), transform.tz()));
        }
        if (transform.hasNonDefaultScale()) {
            data.add(scaleDataValue(transform.sx(), transform.sy(), transform.sz()));
        }
        if (transform.hasNonDefaultLeftRotation()) {
            data.add(leftRotationDataValue(transform.lrx(), transform.lry(), transform.lrz(), transform.lrw()));
        }
        if (transform.hasNonDefaultRightRotation()) {
            data.add(rightRotationDataValue(transform.rrx(), transform.rry(), transform.rrz(), transform.rrw()));
        }
        if (appearance.billboard() != DisplayAppearance.Billboard.FIXED) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_BILLBOARD, appearance.billboard().id()));
        }
        int brightness = appearance.packedBrightness();
        if (brightness != -1) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_BRIGHTNESS, brightness));
        }
        if (appearance.glowing()) {
            data.add(SynchedEntityData.DataValue.create(ENTITY_FLAGS, (byte) 0x40));
        }
        if (appearance.glowColorRgb() != -1) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_GLOW_COLOR, appearance.glowColorRgb()));
        }
        if (appearance.shadowRadius() != 0.0f) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_SHADOW_RADIUS, appearance.shadowRadius()));
        }
        if (appearance.shadowStrength() != 1.0f) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength()));
        }
        if (appearance.viewRange() != 1.0f) {
            data.add(SynchedEntityData.DataValue.create(DISPLAY_VIEW_RANGE, appearance.viewRange()));
        }

        if (type == VirtualEntityType.TEXT_DISPLAY && text != null) {
            data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_TEXT, PaperAdventure.asVanilla(text.text())));
            data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_LINE_WIDTH, text.lineWidth()));
            data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_BACKGROUND, text.backgroundArgb()));
            data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_OPACITY, text.opacity()));
            data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_STYLE, text.styleFlags()));
        } else if (type == VirtualEntityType.BLOCK_DISPLAY) {
            BlockState state = resolveBlockState(blockMaterial, blockData);
            if (state != null) {
                data.add(SynchedEntityData.DataValue.create(BLOCK_DISPLAY_STATE, state));
            }
        } else if (type == VirtualEntityType.ITEM_DISPLAY) {
            if (item != null) {
                data.add(SynchedEntityData.DataValue.create(ITEM_DISPLAY_STACK, CraftItemStack.asNMSCopy(item)));
            }
            data.add(itemDisplayContext == 8
                    ? ITEM_FIXED_DISPLAY
                    : SynchedEntityData.DataValue.create(ITEM_DISPLAY_CONTEXT, ItemDisplayContext.BY_ID.apply(itemDisplayContext).getId()));
        }
        packets.add(new ClientboundSetEntityDataPacket(entityId, data));
        return packets;
    }

    @Override
    @Nullable
    public Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                               Transform next, boolean startInterpolation) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(6);
        if (startInterpolation) {
            data.add(INTERP_DELAY_ZERO);
        }
        if (previous == null || previous.interpolationDuration() != next.interpolationDuration()) {
            int dur = next.interpolationDuration();
            data.add(dur == 0
                    ? INTERP_DURATION_ZERO
                    : SynchedEntityData.DataValue.create(DISPLAY_INTERP_DURATION, dur));
        }
        if (previous == null || !next.sameTranslation(previous)) {
            data.add(translationDataValue(next.tx(), next.ty(), next.tz()));
        }
        if (previous == null || !next.sameScale(previous)) {
            data.add(scaleDataValue(next.sx(), next.sy(), next.sz()));
        }
        if (previous == null || !next.sameLeftRotation(previous)) {
            data.add(leftRotationDataValue(next.lrx(), next.lry(), next.lrz(), next.lrw()));
        }
        if (previous == null || !next.sameRightRotation(previous)) {
            data.add(rightRotationDataValue(next.rrx(), next.rry(), next.rrz(), next.rrw()));
        }
        return data.isEmpty() ? null : new ClientboundSetEntityDataPacket(entityId, data);
    }

    @Override
    public Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance, int interpolationDuration) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(9);
        if (interpolationDuration > 0) {
            data.add(INTERP_DELAY_ZERO);
        }
        data.add(interpolationDuration > 0
                ? SynchedEntityData.DataValue.create(DISPLAY_INTERP_DURATION, interpolationDuration)
                : INTERP_DURATION_ZERO);
        data.add(SynchedEntityData.DataValue.create(DISPLAY_BILLBOARD, appearance.billboard().id()));
        data.add(SynchedEntityData.DataValue.create(DISPLAY_BRIGHTNESS, appearance.packedBrightness()));
        data.add(SynchedEntityData.DataValue.create(ENTITY_FLAGS, (byte) (appearance.glowing() ? 0x40 : 0)));
        data.add(SynchedEntityData.DataValue.create(DISPLAY_GLOW_COLOR, appearance.glowColorRgb()));
        data.add(SynchedEntityData.DataValue.create(DISPLAY_SHADOW_RADIUS, appearance.shadowRadius()));
        data.add(SynchedEntityData.DataValue.create(DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength()));
        data.add(SynchedEntityData.DataValue.create(DISPLAY_VIEW_RANGE, appearance.viewRange()));
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    @Override
    public Object createDisplayTextPacket(int entityId, TextAppearance text) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(5);
        data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_TEXT, PaperAdventure.asVanilla(text.text())));
        data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_LINE_WIDTH, text.lineWidth()));
        data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_BACKGROUND, text.backgroundArgb()));
        data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_OPACITY, text.opacity()));
        data.add(SynchedEntityData.DataValue.create(TEXT_DISPLAY_STYLE, text.styleFlags()));
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    @Override
    public List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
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

    @Override
    public Object createItemEntityMetadataPacket(int entityId, org.bukkit.inventory.ItemStack item, boolean gravity) {
        List<SynchedEntityData.DataValue<?>> data = List.of(
                SynchedEntityData.DataValue.create(ITEM_ENTITY_STACK, CraftItemStack.asNMSCopy(item)),
                SynchedEntityData.DataValue.create(ENTITY_NO_GRAVITY, !gravity)
        );
        return new ClientboundSetEntityDataPacket(entityId, data);
    }

    @Override
    @Nullable
    public Object createSoundPacket(Sound sound, SoundCategory category,
                                    double x, double y, double z,
                                    float volume, float pitch, long seed) {
        Holder<SoundEvent> holder = CraftSound.bukkitToMinecraftHolder(sound);
        return new ClientboundSoundPacket(holder, mapSoundSource(category), x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public Object createSoundPacketByKey(String soundKey, SoundCategory category,
                                         double x, double y, double z,
                                         float volume, float pitch, long seed) {
        return createKeyedSoundPacket(soundKey, mapSoundSource(category), x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public Object createParticlePacket(Particle particle, @Nullable Object data,
                                       boolean overrideLimiter, boolean alwaysShow,
                                       double x, double y, double z,
                                       float dx, float dy, float dz,
                                       float speed, int count) {
        ParticleOptions nmsParticle = CraftParticle.createParticleParam(particle, data);
        return new ClientboundLevelParticlesPacket(
                nmsParticle, overrideLimiter, alwaysShow, x, y, z, dx, dy, dz, speed, count
        );
    }

    protected abstract SynchedEntityData.DataValue<?> translationDataValue(float x, float y, float z);

    protected abstract SynchedEntityData.DataValue<?> scaleDataValue(float x, float y, float z);

    protected abstract SynchedEntityData.DataValue<?> leftRotationDataValue(float x, float y, float z, float w);

    protected abstract SynchedEntityData.DataValue<?> rightRotationDataValue(float x, float y, float z, float w);

    @Nullable
    protected abstract Object createKeyedSoundPacket(String soundKey, SoundSource source,
                                                     double x, double y, double z,
                                                     float volume, float pitch, long seed);

    private static List<SynchedEntityData.DataValue<?>> buildArmorStandData(ArmorStandState state) {
        List<SynchedEntityData.DataValue<?>> data = new ArrayList<>(11);
        byte entityFlags = state.invisible() ? (byte) 0x20 : (byte) 0x00;
        data.add(SynchedEntityData.DataValue.create(ENTITY_FLAGS, entityFlags));
        Optional<Component> name = state.customName() == null
                ? Optional.empty()
                : Optional.of(PaperAdventure.asVanilla(state.customName()));
        data.add(SynchedEntityData.DataValue.create(ENTITY_CUSTOM_NAME, name));
        data.add(SynchedEntityData.DataValue.create(ENTITY_CUSTOM_NAME_VISIBLE, state.customNameVisible()));
        data.add(SynchedEntityData.DataValue.create(ENTITY_NO_GRAVITY, state.noGravity()));

        byte standFlags = 0;
        if (state.small()) standFlags |= 0x01;
        if (state.arms()) standFlags |= 0x04;
        if (state.noBasePlate()) standFlags |= 0x08;
        if (state.marker()) standFlags |= 0x10;
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_FLAGS, standFlags));

        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_HEAD, toRotations(state.headPose())));
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_BODY, toRotations(state.bodyPose())));
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_LEFT_ARM, toRotations(state.leftArmPose())));
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_RIGHT_ARM, toRotations(state.rightArmPose())));
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_LEFT_LEG, toRotations(state.leftLegPose())));
        data.add(SynchedEntityData.DataValue.create(ARMOR_STAND_RIGHT_LEG, toRotations(state.rightLegPose())));
        return data;
    }

    private static Rotations toRotations(float[] pose) {
        return Rotations.createWithoutValidityChecks(pose[0], pose[1], pose[2]);
    }

    private static EntityType<?> mapEntityType(VirtualEntityType type) {
        return switch (type) {
            case ARMOR_STAND -> EntityType.ARMOR_STAND;
            case BLOCK_DISPLAY -> EntityType.BLOCK_DISPLAY;
            case ITEM_DISPLAY -> EntityType.ITEM_DISPLAY;
            case TEXT_DISPLAY -> EntityType.TEXT_DISPLAY;
            case ITEM -> EntityType.ITEM;
        };
    }

    private static net.minecraft.world.entity.EquipmentSlot toNmsSlot(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> net.minecraft.world.entity.EquipmentSlot.MAINHAND;
            case OFF_HAND -> net.minecraft.world.entity.EquipmentSlot.OFFHAND;
            case FEET -> net.minecraft.world.entity.EquipmentSlot.FEET;
            case LEGS -> net.minecraft.world.entity.EquipmentSlot.LEGS;
            case CHEST -> net.minecraft.world.entity.EquipmentSlot.CHEST;
            case HEAD -> net.minecraft.world.entity.EquipmentSlot.HEAD;
            case BODY -> net.minecraft.world.entity.EquipmentSlot.BODY;
        };
    }

    private static SoundSource mapSoundSource(@Nullable SoundCategory category) {
        if (category == null) {
            return SoundSource.MASTER;
        }
        return switch (category) {
            case MASTER -> SoundSource.MASTER;
            case MUSIC -> SoundSource.MUSIC;
            case RECORDS -> SoundSource.RECORDS;
            case WEATHER -> SoundSource.WEATHER;
            case BLOCKS -> SoundSource.BLOCKS;
            case HOSTILE -> SoundSource.HOSTILE;
            case NEUTRAL -> SoundSource.NEUTRAL;
            case PLAYERS -> SoundSource.PLAYERS;
            case AMBIENT -> SoundSource.AMBIENT;
            case VOICE -> SoundSource.VOICE;
            default -> SoundSource.MASTER;
        };
    }

    @Nullable
    private static BlockState resolveBlockState(@Nullable Material material, @Nullable String blockData) {
        if (blockData != null && !blockData.isBlank()) {
            if (BLOCK_DATA_CACHE.size() >= MAX_CACHE_ENTRIES) {
                BLOCK_DATA_CACHE.clear();
            }
            return BLOCK_DATA_CACHE.computeIfAbsent(blockData,
                    raw -> ((CraftBlockData) Bukkit.createBlockData(raw)).getState());
        }
        if (material == null) {
            return null;
        }
        if (BLOCK_STATE_CACHE.size() >= MAX_CACHE_ENTRIES) {
            BLOCK_STATE_CACHE.clear();
        }
        return BLOCK_STATE_CACHE.computeIfAbsent(material, m -> CraftMagicNumbers.getBlock(m).defaultBlockState());
    }

    static List<Object> chunkBundles(List<Packet<? super ClientGamePacketListener>> packets) {
        return chunkBundles(packets, MAX_BUNDLE_PACKETS);
    }

    static List<Object> chunkBundles(List<Packet<? super ClientGamePacketListener>> packets, int maxPerBundle) {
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

    @Nullable
    private static Field resolveField(Class<?> owner, String name) {
        Class<?> current = owner;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    @Nullable
    private static Field resolveChannelField() {
        try {
            Class<?> connClass = Class.forName("net.minecraft.network.Connection");
            Field field = connClass.getDeclaredField("channel");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Method resolveChannelWritableMethod() {
        try {
            Class<?> channelClass = Class.forName("io.netty.channel.Channel");
            return channelClass.getMethod("isWritable");
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    protected static <T> EntityDataAccessor<T> privateDataAccessor(Class<?> owner, String fieldName) {
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return (EntityDataAccessor<T>) field.get(null);
        } catch (ReflectiveOperationException ex) {
            ExceptionInInitializerError error = new ExceptionInInitializerError(
                    "Failed to resolve EntityDataAccessor " + owner.getName() + "#" + fieldName
            );
            error.initCause(ex);
            throw error;
        }
    }

    @Nullable
    private static AtomicInteger resolveNmsEntityCounter() {
        try {
            Field field = Entity.class.getDeclaredField("ENTITY_COUNTER");
            field.setAccessible(true);
            return (AtomicInteger) field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
