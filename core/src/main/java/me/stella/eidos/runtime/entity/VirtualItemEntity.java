package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual dropped item entity.
 */
public final class VirtualItemEntity extends AbstractVirtualEntity {

    private volatile ItemStack item;
    private volatile boolean gravity;

    public VirtualItemEntity(VirtualEntityManager manager,
                      ScopeId owner,
                      int entityId,
                      EntityPosition initialPosition,
                      ItemStack initialItem,
                      boolean gravity) {
        super(manager, owner, entityId, VirtualEntityType.ITEM, initialPosition);
        this.item = Objects.requireNonNull(initialItem, "initialItem cannot be null").clone();
        this.gravity = gravity;
    }

    public ItemStack item() {
        return item.clone();
    }

    public void setItem(ItemStack newItem) {
        Objects.requireNonNull(newItem, "newItem cannot be null");
        this.item = newItem.clone();
        markMetadataDirty();
    }

    public boolean gravity() {
        return gravity;
    }

    public void setGravity(boolean gravity) {
        if (this.gravity == gravity) {
            return;
        }
        this.gravity = gravity;
        markMetadataDirty();
    }

    @Override
    protected int metadataFingerprint() {
        return Objects.hash(item, gravity);
    }

    @Override
    protected List<Object> buildSpawnPackets(EntityPosition at) {
        return bridge.createItemEntitySpawnPackets(entityId(), entityUuid(), at, item, gravity);
    }

    @Override
    protected List<Object> buildDirtyMetadataPackets() {
        return List.of(bridge.createItemEntityMetadataPacket(entityId(), item, gravity));
    }
}
