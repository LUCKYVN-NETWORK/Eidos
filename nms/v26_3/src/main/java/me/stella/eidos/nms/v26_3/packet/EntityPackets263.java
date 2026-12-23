package me.stella.eidos.nms.v26_3.packet;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import me.stella.eidos.nms.common.contract.EntityPackets;
import me.stella.eidos.nms.common.contract.MetadataWriter;
import me.stella.eidos.nms.v26_3.codec.Types263;
import me.stella.eidos.nms.v26_3.metadata.MetadataWriter263;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.network.protocol.game.VecDelta;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 1.21.11 entity packet constructors. The attribute snapshot constructor of
 * {@code ClientboundUpdateAttributesPacket} is public on Leaf but private on Paper, so it is bound once
 * through a constant method handle.
 */
public final class EntityPackets263 implements EntityPackets {

    private static final @Nullable AtomicInteger NMS_ENTITY_COUNTER = resolveEntityCounter();
    private static final AtomicInteger FALLBACK_ENTITY_COUNTER = new AtomicInteger(Integer.MAX_VALUE - 16_000_000);
    private static final @Nullable MethodHandle ATTRIBUTES_PACKET = resolveAttributesConstructor();

    @Nullable
    private static AtomicInteger resolveEntityCounter() {
        try {
            Field field = ServerLevel.class.getDeclaredField("ENTITY_COUNTER");
            field.setAccessible(true);
            return (AtomicInteger) field.get(null);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    @Nullable
    private static MethodHandle resolveAttributesConstructor() {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(
                    ClientboundUpdateAttributesPacket.class, MethodHandles.lookup());
            return lookup.findConstructor(ClientboundUpdateAttributesPacket.class,
                            MethodType.methodType(void.class, int.class, List.class))
                    .asType(MethodType.methodType(Object.class, int.class, List.class));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Reports bindings this facet needs on the running server.
     */
    public static List<String> missing() {
        List<String> missing = new ArrayList<>(2);
        if (NMS_ENTITY_COUNTER == null) {
            missing.add("ServerLevel#ENTITY_COUNTER");
        }
        if (ATTRIBUTES_PACKET == null) {
            missing.add("ClientboundUpdateAttributesPacket(int, List)");
        }
        return missing;
    }

    @Override
    public int nextEntityId() {
        AtomicInteger counter = NMS_ENTITY_COUNTER;
        if (counter == null) {
            return FALLBACK_ENTITY_COUNTER.getAndDecrement();
        }
        // ServerLevel#getNextEntityId never hands out 0, including after the counter wraps.
        int id = counter.incrementAndGet();
        return id != 0 ? id : counter.incrementAndGet();
    }

    @Override
    public Object addEntity(int entityId, UUID uuid, VirtualEntityType type,
                            double x, double y, double z, float yaw, float pitch) {
        return new ClientboundAddEntityPacket(entityId, uuid, x, y, z, pitch, yaw,
                Types263.entityType(type), 0, Vec3.ZERO, yaw);
    }

    @Override
    public Object positionSync(int entityId, double x, double y, double z, float yaw, float pitch) {
        return new ClientboundEntityPositionSyncPacket(
                entityId, PositionPath.of(new Vec3(x, y, z)), yaw, pitch, false);
    }

    @Override
    public Object relativeMove(int entityId, short dx, short dy, short dz,
                               byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        if (hasPos && hasRot) {
            return new ClientboundMoveEntityPacket.PosRot(entityId, new VecDelta.Linear(dx, dy, dz), yawByte, pitchByte, false);
        }
        if (hasPos) {
            return new ClientboundMoveEntityPacket.Pos(entityId, new VecDelta.Linear(dx, dy, dz), false);
        }
        return new ClientboundMoveEntityPacket.Rot(entityId, yawByte, pitchByte, false);
    }

    @Override
    public Object headRotation(int entityId, float yaw) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(8));
        try {
            buf.writeVarInt(entityId);
            buf.writeByte((byte) Math.floor(yaw * 256.0f / 360.0f));
            return ClientboundRotateHeadPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    @Override
    public Object removeEntities(int[] entityIds) {
        return new ClientboundRemoveEntitiesPacket(entityIds);
    }

    @Override
    public Object motion(int entityId, double vx, double vy, double vz) {
        return new ClientboundSetEntityMotionPacket(entityId, new Vec3(vx, vy, vz));
    }

    @Override
    public Object passengers(int entityId, int[] passengerIds) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(
                Unpooled.buffer(), MinecraftServer.getServer().registryAccess());
        try {
            buf.writeVarInt(entityId);
            buf.writeVarIntArray(passengerIds);
            return ClientboundSetPassengersPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    @Override
    public Object equipment(int entityId, Map<EquipmentSlot, ItemStack> equipment) {
        List<Pair<net.minecraft.world.entity.EquipmentSlot, net.minecraft.world.item.ItemStack>> list =
                new ArrayList<>(equipment.size());
        for (Map.Entry<EquipmentSlot, ItemStack> entry : equipment.entrySet()) {
            if (entry.getValue() != null) {
                list.add(Pair.of(Types263.slot(entry.getKey()), CraftItemStack.asNMSCopy(entry.getValue())));
            }
        }
        return new ClientboundSetEquipmentPacket(entityId, list);
    }

    @Override
    public Object scaleAttribute(int entityId, double scale) {
        List<ClientboundUpdateAttributesPacket.AttributeSnapshot> snapshots = List.of(
                new ClientboundUpdateAttributesPacket.AttributeSnapshot(Attributes.SCALE, scale, List.of()));
        try {
            return (Object) ATTRIBUTES_PACKET.invokeExact(entityId, (List<?>) snapshots);
        } catch (Throwable ex) {
            throw new IllegalStateException("Failed to construct ClientboundUpdateAttributesPacket", ex);
        }
    }

    @Override
    public MetadataWriter metadata(int entityId, int expectedFields) {
        return new MetadataWriter263(entityId, expectedFields);
    }
}
