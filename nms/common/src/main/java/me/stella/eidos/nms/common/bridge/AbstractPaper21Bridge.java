package me.stella.eidos.nms.common.bridge;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.nms.common.access.EntityMetadataAccessors;
import me.stella.eidos.nms.common.codec.NmsTypeConverter;
import me.stella.eidos.nms.common.codec.PacketSizeEstimator;
import me.stella.eidos.nms.common.packet.EntityPacketFactory;
import me.stella.eidos.nms.common.packet.HudAndWorldPacketFactory;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundSource;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Shared Mojang-mapped 1.21.x {@link PlatformBridge} implementation.
 * Version-divergent JOML accessor types, resource key factories, and ItemStack NBT codecs
 * are isolated into protected hooks.
 */
public abstract class AbstractPaper21Bridge implements PlatformBridge, EntityPacketFactory.TransformHooks {

    private final AtomicSlot<HolderLookup.Provider> registryLookup = AtomicSlot.empty();

    @Override
    public void verifyCompatibility() {
        EntityMetadataAccessors.verifyInitialized();
    }

    @Override
    public int nextEntityId() {
        if (EntityMetadataAccessors.NMS_ENTITY_COUNTER != null) {
            return EntityMetadataAccessors.NMS_ENTITY_COUNTER.incrementAndGet();
        }
        return EntityMetadataAccessors.FALLBACK_ENTITY_COUNTER.getAndDecrement();
    }

    @Override
    @Nullable
    public Object resolveConnectionHandle(Player viewer) {
        return viewer == null ? null : ((CraftPlayer) viewer).getHandle().connection;
    }

    @Override
    public boolean isHandleConnected(@Nullable Object handle) {
        return handle instanceof ServerGamePacketListenerImpl conn && !conn.isDisconnected();
    }

    @Override
    public boolean isHandleWritable(@Nullable Object handle) {
        if (!(handle instanceof ServerGamePacketListenerImpl conn) || conn.isDisconnected()) {
            return false;
        }
        if (EntityMetadataAccessors.CONNECTION_FIELD == null
                || EntityMetadataAccessors.CHANNEL_FIELD == null
                || EntityMetadataAccessors.CHANNEL_IS_WRITABLE == null) {
            return true;
        }
        try {
            Object nmsConn = EntityMetadataAccessors.CONNECTION_FIELD.get(conn);
            if (nmsConn == null) {
                return false;
            }
            Object channel = EntityMetadataAccessors.CHANNEL_FIELD.get(nmsConn);
            if (channel == null) {
                return false;
            }
            return Boolean.TRUE.equals(EntityMetadataAccessors.CHANNEL_IS_WRITABLE.invoke(channel));
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public long pendingOutboundBytes(@Nullable Object handle) {
        if (!(handle instanceof ServerGamePacketListenerImpl conn) || conn.isDisconnected()
                || EntityMetadataAccessors.CONNECTION_FIELD == null
                || EntityMetadataAccessors.CHANNEL_FIELD == null
                || EntityMetadataAccessors.CHANNEL_UNSAFE == null
                || EntityMetadataAccessors.OUTBOUND_BUFFER == null
                || EntityMetadataAccessors.TOTAL_PENDING_WRITE_BYTES == null) {
            return -1L;
        }
        try {
            Object nmsConn = EntityMetadataAccessors.CONNECTION_FIELD.get(conn);
            if (nmsConn == null) {
                return -1L;
            }
            Object channel = EntityMetadataAccessors.CHANNEL_FIELD.get(nmsConn);
            if (channel == null) {
                return -1L;
            }
            Object unsafe = EntityMetadataAccessors.CHANNEL_UNSAFE.invoke(channel);
            Object outbound = unsafe == null ? null : EntityMetadataAccessors.OUTBOUND_BUFFER.invoke(unsafe);
            return outbound == null ? -1L : (Long) EntityMetadataAccessors.TOTAL_PENDING_WRITE_BYTES.invoke(outbound);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    @Override
    public int packetCount(@Nullable List<Object> packets) {
        return EntityPacketFactory.packetCount(packets);
    }

    @Override
    public int estimatePacketBytes(@Nullable Object packet) {
        return PacketSizeEstimator.estimateBytes(packet);
    }

    @Override
    public void sendPacket(Player viewer, Object packet) {
        if (packet != null && viewer != null && viewer.isOnline()) {
            ServerGamePacketListenerImpl conn = ((CraftPlayer) viewer).getHandle().connection;
            if (!conn.isDisconnected()) {
                conn.send((Packet<?>) packet);
            }
        }
    }

    @Override
    public void sendPacketToHandle(@Nullable Object handle, Object packet) {
        if (packet != null && handle instanceof ServerGamePacketListenerImpl conn && !conn.isDisconnected()) {
            conn.send((Packet<?>) packet);
        }
    }

    @Override
    public List<Object> coalesce(List<Object> packets) {
        return coalesceBounded(packets, MAX_BUNDLE_PACKETS);
    }

    @Override
    public List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        return EntityPacketFactory.coalesceBounded(packets, maxPacketsPerBundle);
    }

    @Override
    public Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                        double x, double y, double z, float yaw, float pitch) {
        return EntityPacketFactory.createAddEntityPacket(entityId, entityUuid, type, x, y, z, yaw, pitch);
    }

    @Override
    public Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return EntityPacketFactory.createPositionSyncPacket(entityId, x, y, z, yaw, pitch);
    }

    @Override
    public Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                           byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        return EntityPacketFactory.createRelativeMovePacket(entityId, dx, dy, dz, yawByte, pitchByte, hasPos, hasRot);
    }

    @Override
    public Object createHeadRotationPacket(int entityId, float yaw) {
        return EntityPacketFactory.createHeadRotationPacket(entityId, yaw);
    }

    @Override
    public Object createRemoveEntitiesPacket(int[] entityIds) {
        return EntityPacketFactory.createRemoveEntitiesPacket(entityIds);
    }

    @Override
    public Object createEntityMotionPacket(int entityId, double vx, double vy, double vz) {
        return EntityPacketFactory.createEntityMotionPacket(entityId, vx, vy, vz);
    }

    @Override
    public List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state) {
        return EntityPacketFactory.createArmorStandSpawnPackets(entityId, uuid, pos, state);
    }

    @Override
    public List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state) {
        return EntityPacketFactory.createArmorStandMetadataPackets(entityId, state);
    }

    @Override
    public Object createArmorStandScalePacket(int entityId, double scale) {
        return EntityPacketFactory.createArmorStandScalePacket(entityId, scale);
    }

    @Override
    public Object createEquipmentPacket(int entityId, Map<EquipmentSlot, ItemStack> equipment) {
        return EntityPacketFactory.createEquipmentPacket(entityId, equipment);
    }

    @Override
    public Object createPassengersPacket(int entityId, int[] passengerIds) {
        return EntityPacketFactory.createPassengersPacket(entityId, passengerIds);
    }

    @Override
    public List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                                  Transform transform, DisplayAppearance appearance,
                                                  @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                                  @Nullable String blockData, @Nullable ItemStack item,
                                                  int itemDisplayContext, int teleportDuration) {
        return EntityPacketFactory.createDisplaySpawnPackets(
                entityId, uuid, type, pos, transform, appearance, text,
                blockMaterial, blockData, item, itemDisplayContext, teleportDuration, this
        );
    }

    @Override
    @Nullable
    public Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                               Transform next, boolean startInterpolation) {
        return EntityPacketFactory.createDisplayTransformPacket(entityId, previous, next, startInterpolation, this);
    }

    @Override
    public Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance, int interpolationDuration) {
        return EntityPacketFactory.createDisplayAppearancePacket(entityId, appearance, interpolationDuration);
    }

    @Override
    public Object createDisplayTextPacket(int entityId, TextAppearance text) {
        return EntityPacketFactory.createDisplayTextPacket(entityId, text);
    }

    @Override
    public List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                                     ItemStack item, boolean gravity) {
        return EntityPacketFactory.createItemEntitySpawnPackets(entityId, uuid, pos, item, gravity);
    }

    @Override
    public Object createItemEntityMetadataPacket(int entityId, ItemStack item, boolean gravity) {
        return EntityPacketFactory.createItemEntityMetadataPacket(entityId, item, gravity);
    }

    @Override
    public Object createSoundPacket(Sound sound, SoundCategory category,
                                    double x, double y, double z,
                                    float volume, float pitch, long seed) {
        return HudAndWorldPacketFactory.createSoundPacket(sound, category, x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public Object createSoundPacketByKey(String soundKey, SoundCategory category,
                                         double x, double y, double z,
                                         float volume, float pitch, long seed) {
        return createKeyedSoundPacket(soundKey, NmsTypeConverter.mapSoundSource(category), x, y, z, volume, pitch, seed);
    }

    @Override
    public Object createParticlePacket(Particle particle, @Nullable Object data,
                                       boolean overrideLimiter, boolean alwaysShow,
                                       double x, double y, double z,
                                       float dx, float dy, float dz,
                                       float speed, int count) {
        return HudAndWorldPacketFactory.createParticlePacket(
                particle, data, overrideLimiter, alwaysShow, x, y, z, dx, dy, dz, speed, count
        );
    }

    @Override
    public Object createActionBarPacket(Component text) {
        return HudAndWorldPacketFactory.createActionBarPacket(text);
    }

    @Override
    public List<Object> createTitlePackets(Title title) {
        return HudAndWorldPacketFactory.createTitlePackets(title);
    }

    @Override
    public Object createClearTitlePacket(boolean resetTimes) {
        return HudAndWorldPacketFactory.createClearTitlePacket(resetTimes);
    }

    @Override
    @Nullable
    public Object createBossBarPacket(BossBarPatch patch) {
        return HudAndWorldPacketFactory.createBossBarPacket(patch);
    }

    @Override
    public Object createScreenTintPacket(double centerX, double centerZ, int intensity) {
        return HudAndWorldPacketFactory.createScreenTintPacket(centerX, centerZ, intensity);
    }

    @Override
    @Nullable
    public Object createBorderRevertPacket(World world) {
        return HudAndWorldPacketFactory.createBorderRevertPacket(world);
    }

    @Override
    @Nullable
    public Object createFakeBlockPacket(int x, int y, int z, Material material, @Nullable String blockData) {
        return HudAndWorldPacketFactory.createFakeBlockPacket(x, y, z, material, blockData);
    }

    @Override
    public Object createChunkRenderDistancePacket(int viewDistance) {
        return HudAndWorldPacketFactory.createChunkRenderDistancePacket(viewDistance);
    }

    @Override
    public Object createSimulationDistancePacket(int simulationDistance) {
        return HudAndWorldPacketFactory.createSimulationDistancePacket(simulationDistance);
    }

    @Override
    @Nullable
    public Path dimensionPath(World world) {
        return HudAndWorldPacketFactory.dimensionPath(world);
    }

    @Override
    @Nullable
    public ItemStack deserializeItemFromNamedRootNbt(byte[] namedRootCompound) {
        if (namedRootCompound == null || namedRootCompound.length == 0) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(namedRootCompound))) {
            CompoundTag itemTag = NbtIo.read(in);
            net.minecraft.world.item.ItemStack nms = parseNmsItemFromCompound(registryProvider(), itemTag);
            if (nms == null || nms.isEmpty()) {
                return null;
            }
            return CraftItemStack.asBukkitCopy(nms);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    public byte @Nullable [] serializeItemToNamedRootNbt(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        net.minecraft.world.item.ItemStack nms = CraftItemStack.asNMSCopy(item);
        if (nms.isEmpty()) {
            return null;
        }
        CompoundTag tag = saveNmsItemToCompound(registryProvider(), nms);
        if (tag == null) {
            return null;
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(baos)) {
            NbtIo.write(tag, out);
            return baos.toByteArray();
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    public void releaseRegistryCache() {
        registryLookup.clear();
    }

    protected final HolderLookup.Provider registryProvider() {
        return registryLookup.provide(() -> ((CraftServer) Bukkit.getServer()).getHandle().getServer().registryAccess());
    }

    @Override
    public SynchedEntityData.DataValue<?> translation(float x, float y, float z) {
        return translationDataValue(x, y, z);
    }

    @Override
    public SynchedEntityData.DataValue<?> scale(float x, float y, float z) {
        return scaleDataValue(x, y, z);
    }

    @Override
    public SynchedEntityData.DataValue<?> leftRotation(float x, float y, float z, float w) {
        return leftRotationDataValue(x, y, z, w);
    }

    @Override
    public SynchedEntityData.DataValue<?> rightRotation(float x, float y, float z, float w) {
        return rightRotationDataValue(x, y, z, w);
    }

    protected abstract SynchedEntityData.DataValue<?> translationDataValue(float x, float y, float z);

    protected abstract SynchedEntityData.DataValue<?> scaleDataValue(float x, float y, float z);

    protected abstract SynchedEntityData.DataValue<?> leftRotationDataValue(float x, float y, float z, float w);

    protected abstract SynchedEntityData.DataValue<?> rightRotationDataValue(float x, float y, float z, float w);

    @Nullable
    protected abstract Object createKeyedSoundPacket(String soundKey, SoundSource source,
                                                     double x, double y, double z,
                                                     float volume, float pitch, long seed);

    @Nullable
    protected abstract net.minecraft.world.item.ItemStack parseNmsItemFromCompound(
            HolderLookup.Provider provider, CompoundTag tag);

    @Nullable
    protected abstract CompoundTag saveNmsItemToCompound(
            HolderLookup.Provider provider, net.minecraft.world.item.ItemStack nmsItem);
}
