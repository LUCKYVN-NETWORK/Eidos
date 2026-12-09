package me.stella.eidos.nms.common.contract;

import me.stella.eidos.runtime.entity.VirtualEntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;

/**
 * Single-packet entity constructors implemented by each version module against its own server jar.
 * <p>
 * One method per packet kind with primitive arguments, so calls from the composers stay monomorphic
 * and allocate nothing beyond the packet itself. Implementations must be stateless and thread-safe.
 * Returned packets are opaque and immutable once returned.
 */
public interface EntityPackets {

    int nextEntityId();

    Object addEntity(int entityId, UUID uuid, VirtualEntityType type,
                     double x, double y, double z, float yaw, float pitch);

    Object positionSync(int entityId, double x, double y, double z, float yaw, float pitch);

    Object relativeMove(int entityId, short dx, short dy, short dz,
                        byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot);

    Object headRotation(int entityId, float yaw);

    Object removeEntities(int[] entityIds);

    Object motion(int entityId, double vx, double vy, double vz);

    Object passengers(int entityId, int[] passengerIds);

    Object equipment(int entityId, Map<EquipmentSlot, ItemStack> equipment);

    Object scaleAttribute(int entityId, double scale);

    /**
     * @param expectedFields capacity hint for the number of fields about to be written
     */
    MetadataWriter metadata(int entityId, int expectedFields);
}
