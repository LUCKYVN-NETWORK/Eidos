package me.stella.eidos.runtime.entity;

import me.stella.eidos.runtime.model.EntityPosition;

import java.util.Set;
import java.util.UUID;

/**
 * Packet-backed virtual entity decoupled from Bukkit's native entity lifecycle.
 */
public interface VirtualEntity {

    int entityId();

    UUID entityUuid();

    VirtualEntityType type();

    EntityPosition position();

    /**
     * Updates position and recalculates viewer render budgets.
     */
    void setPosition(EntityPosition position);

    /**
     * Updates position and re-ranks viewers only once the entity has moved 2 blocks horizontally from where they
     * were last ranked (ideal for fixed-viewer animations); a smaller move leaves the render budgets as they are.
     */
    void setPositionFast(EntityPosition position);

    /**
     * Horizontal distance in blocks beyond which this entity is not sent to a viewer, overriding the type
     * range or the global render range (in vanilla mode it is still limited by the viewer's send view distance);
     * {@code 0} when the type or global range applies. Pinned viewers ignore the range.
     */
    double renderRange();

    /**
     * Overrides the render range for this entity. Zero, a negative value or NaN restores the type or global range;
     * {@link Double#POSITIVE_INFINITY} means never out of range. Re-ranks the logical viewers.
     */
    void setRenderRange(double blocks);

    boolean isVisible();

    void setVisible(boolean visible);

    void lockVisibility();

    void unlockVisibility();

    void addViewer(UUID playerId);

    void removeViewer(UUID playerId);

    Set<UUID> logicalViewers();

    Set<UUID> renderedViewers();

    void pinViewer(UUID playerId);

    void unpinViewer(UUID playerId);

    void setViewerBlacklisted(UUID playerId, boolean blacklisted);

    boolean isDestroyed();

    void destroy();
}
