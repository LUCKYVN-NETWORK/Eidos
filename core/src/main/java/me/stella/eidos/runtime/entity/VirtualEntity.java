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
