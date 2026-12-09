package me.stella.eidos.runtime.entity;

import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual Display entity ({@code BLOCK_DISPLAY}, {@code ITEM_DISPLAY}, or {@code TEXT_DISPLAY}).
 */
public final class VirtualDisplayEntity extends AbstractVirtualEntity {

    private volatile Transform transform;
    private volatile Transform previousSentTransform;
    private volatile DisplayAppearance appearance;
    private volatile @Nullable TextAppearance textAppearance;
    private volatile @Nullable Material blockMaterial;
    private volatile @Nullable String blockData;
    private volatile @Nullable ItemStack item;
    private volatile int itemDisplayContext = 8; // FIXED
    private volatile int teleportDuration = 0;

    private volatile boolean transformDirty;
    private volatile boolean appearanceDirty;
    private volatile boolean textDirty;

    public VirtualDisplayEntity(VirtualEntityManager manager,
                         int entityId,
                         VirtualEntityType type,
                         EntityPosition initialPosition,
                         Transform initialTransform,
                         DisplayAppearance initialAppearance) {
        super(manager, entityId, validateDisplayType(type), initialPosition);
        this.transform = Objects.requireNonNull(initialTransform, "initialTransform cannot be null");
        this.previousSentTransform = this.transform;
        this.appearance = Objects.requireNonNull(initialAppearance, "initialAppearance cannot be null");
    }

    private static VirtualEntityType validateDisplayType(VirtualEntityType type) {
        if (type != VirtualEntityType.BLOCK_DISPLAY
                && type != VirtualEntityType.ITEM_DISPLAY
                && type != VirtualEntityType.TEXT_DISPLAY) {
            throw new IllegalArgumentException("Expected a Display entity type, got " + type);
        }
        return type;
    }

    @Override
    public boolean requiresDisplayProtocol() {
        return true;
    }

    public Transform transform() {
        return transform;
    }

    public void setTransform(Transform newTransform) {
        Objects.requireNonNull(newTransform, "newTransform cannot be null");
        if (newTransform.equals(this.transform)) {
            return;
        }
        this.transform = newTransform;
        this.transformDirty = true;
        markMetadataDirty();
    }

    public DisplayAppearance appearance() {
        return appearance;
    }

    public void setAppearance(DisplayAppearance newAppearance) {
        Objects.requireNonNull(newAppearance, "newAppearance cannot be null");
        if (newAppearance.equals(this.appearance)) {
            return;
        }
        this.appearance = newAppearance;
        this.appearanceDirty = true;
        markMetadataDirty();
    }

    @Nullable
    public TextAppearance textAppearance() {
        return textAppearance;
    }

    public void setTextAppearance(@Nullable TextAppearance newText) {
        if (Objects.equals(this.textAppearance, newText)) {
            return;
        }
        this.textAppearance = newText;
        this.textDirty = true;
        markMetadataDirty();
    }

    public void setBlock(@Nullable Material material, @Nullable String blockData) {
        this.blockMaterial = material;
        this.blockData = blockData;
        markMetadataDirty();
    }

    public void setItem(@Nullable ItemStack item, int itemDisplayContext) {
        this.item = item == null ? null : item.clone();
        this.itemDisplayContext = itemDisplayContext;
        markMetadataDirty();
    }

    public void setTeleportDuration(int teleportDuration) {
        this.teleportDuration = Math.max(0, teleportDuration);
    }

    @Override
    protected int metadataFingerprint() {
        return Objects.hash(transform, appearance, textAppearance, blockMaterial, blockData, item, itemDisplayContext);
    }

    @Override
    protected List<Object> buildSpawnPackets(EntityPosition at) {
        this.previousSentTransform = transform;
        return bridge.createDisplaySpawnPackets(
                entityId(), entityUuid(), type(), at,
                transform, appearance, textAppearance,
                blockMaterial, blockData, item, itemDisplayContext, teleportDuration
        );
    }

    @Override
    protected List<Object> buildDirtyMetadataPackets() {
        List<Object> packets = new ArrayList<>(3);
        if (transformDirty) {
            transformDirty = false;
            Transform next = this.transform;
            Transform prev = this.previousSentTransform;
            Object pkt = bridge.createDisplayTransformPacket(
                    entityId(), prev, next, next.interpolationDuration() > 0
            );
            this.previousSentTransform = next;
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        if (appearanceDirty) {
            appearanceDirty = false;
            packets.add(bridge.createDisplayAppearancePacket(entityId(), appearance, transform.interpolationDuration()));
        }
        if (textDirty && textAppearance != null) {
            textDirty = false;
            packets.add(bridge.createDisplayTextPacket(entityId(), textAppearance));
        }
        return packets;
    }

    @Override
    protected List<Object> buildResyncMetadataPackets(int recommendedInterpolationTicks) {
        List<Object> packets = new ArrayList<>(3);
        Transform current = this.transform;
        Transform resyncTransform = current.withInterpolationDuration(
                Math.max(current.interpolationDuration(), recommendedInterpolationTicks)
        );
        Object transformPkt = bridge.createDisplayTransformPacket(
                entityId(), null, resyncTransform, resyncTransform.interpolationDuration() > 0
        );
        this.previousSentTransform = current;
        if (transformPkt != null) {
            packets.add(transformPkt);
        }
        DisplayAppearance currentAppearance = this.appearance;
        if (appearanceDirty || !DisplayAppearance.DEFAULT.equals(currentAppearance)) {
            appearanceDirty = false;
            packets.add(bridge.createDisplayAppearancePacket(
                    entityId(), currentAppearance, resyncTransform.interpolationDuration()
            ));
        }
        TextAppearance currentText = this.textAppearance;
        if (currentText != null) {
            textDirty = false;
            packets.add(bridge.createDisplayTextPacket(entityId(), currentText));
        }
        return packets;
    }
}
