package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual armor stand. Created with {@code EidosScope#entities().createArmorStand}; see
 * {@link VirtualEntity} for visibility, sending and lifecycle rules.
 */
public final class VirtualArmorStandEntity extends AbstractVirtualEntity {

    private volatile ArmorStandState state;

    /** Engine-only; plugins create entities through their scope. */
    @ApiStatus.Internal
    public VirtualArmorStandEntity(VirtualEntityManager manager,
                            ScopeId owner,
                            int entityId,
                            EntityPosition initialPosition,
                            ArmorStandState initialState) {
        super(manager, owner, entityId, VirtualEntityType.ARMOR_STAND, initialPosition);
        this.state = Objects.requireNonNull(initialState, "initialState cannot be null");
    }

    /**
     * The current state.
     *
     * @return an immutable state
     */
    public ArmorStandState state() {
        return state;
    }

    /**
     * Replaces the whole state (flags, poses, name, equipment, passengers). Viewers that already see the stand get
     * the changed metadata, scale, passengers and equipment packets with the next flush. Setting an equal state
     * sends nothing; after destroy it is ignored.
     * <p>
     * Threading: any thread. Lifecycle: the state is retained until the entity is destroyed.
     *
     * @param newState the new state, not null
     * @throws NullPointerException if {@code newState} is null
     */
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
