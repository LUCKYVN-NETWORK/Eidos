package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;

import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual ArmorStand entity.
 */
public final class VirtualArmorStandEntity extends AbstractVirtualEntity {

    private volatile ArmorStandState state;

    public VirtualArmorStandEntity(VirtualEntityManager manager,
                            ScopeId owner,
                            int entityId,
                            EntityPosition initialPosition,
                            ArmorStandState initialState) {
        super(manager, owner, entityId, VirtualEntityType.ARMOR_STAND, initialPosition);
        this.state = Objects.requireNonNull(initialState, "initialState cannot be null");
    }

    public ArmorStandState state() {
        return state;
    }

    public void setState(ArmorStandState newState) {
        Objects.requireNonNull(newState, "newState cannot be null");
        if (newState.equals(this.state)) {
            return;
        }
        this.state = newState;
        markMetadataDirty();
    }

    @Override
    protected int metadataFingerprint() {
        return state.stateFingerprint();
    }

    @Override
    protected List<Object> buildSpawnPackets(EntityPosition at) {
        return bridge.createArmorStandSpawnPackets(entityId(), entityUuid(), at, state);
    }

    @Override
    protected List<Object> buildDirtyMetadataPackets() {
        return bridge.createArmorStandMetadataPackets(entityId(), state);
    }
}
