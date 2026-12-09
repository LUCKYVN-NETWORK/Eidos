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
     * Updates position without recomputing viewer render budgets (ideal for fixed-viewer animations).
     */
    void setPositionFast(EntityPosition position);

    /**
     * Horizontal distance in blocks beyond which this entity is not sent to a viewer, overriding the global
     * render range; {@code 0} when the global value applies. Pinned viewers ignore the range.
     */
    double renderRange();

    /**
     * Overrides the global render range for this entity. Zero, a negative value or NaN restores the global value;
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
