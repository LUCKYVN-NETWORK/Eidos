package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual dropped item. Created with {@code EidosScope#entities().createItem}; see
 * {@link VirtualEntity} for visibility, sending and lifecycle rules. It exists only in packets, so it cannot
 * be picked up.
 */
public final class VirtualItemEntity extends AbstractVirtualEntity {

    private volatile ItemStack item;
    private volatile boolean gravity;

    /** Engine-only; plugins create entities through their scope. */
    @ApiStatus.Internal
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

    /**
     * The shown item.
     *
     * @return a copy; changing it does not change the entity
     */
    public ItemStack item() {
        return item.clone();
    }

    /**
     * Replaces the shown item; viewers that already see the entity get the new metadata with the next flush.
     * Ignored after destroy.
     * <p>
     * Threading: any thread.
     *
     * @param newItem the item, not null; it is copied
     * @throws NullPointerException if {@code newItem} is null
     */
    public void setItem(ItemStack newItem) {
        Objects.requireNonNull(newItem, "newItem cannot be null");
        this.item = newItem.clone();
        markMetadataDirty();
    }

    /**
     * Whether the client lets the item fall.
     *
     * @return the gravity flag
     */
    public boolean gravity() {
        return gravity;
    }

    /**
     * Sets whether the client lets the item fall; sent to viewers that already see it with the next flush.
     *
     * @param gravity {@code true} to let it fall
     */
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
