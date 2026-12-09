package me.stella.eidos.runtime.entity;

import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.RelativeMoveTracker;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Shared thread-safe virtual entity base with UUID-only viewer tracking, dirty-flag coalescing,
 * per-viewer state deduplication, and strict per-viewer FIFO packet ordering.
 */
public abstract class AbstractVirtualEntity implements VirtualEntity {

    protected final VirtualEntityManager manager;
    protected final PlatformBridge bridge;
    protected final EidosExecutor executor;
    protected final PlayerSpatialIndex spatialIndex;
    protected final PacketFrameCoordinator frameCoordinator;

    private final int entityId;
    private final UUID entityUuid;
    private final VirtualEntityType type;

    private final Set<UUID> logicalViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> desiredRenderedViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> renderedViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pinnedViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> instanceBlacklist = ConcurrentHashMap.newKeySet();

    private final Map<UUID, Integer> lastPositionHashByViewer = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> lastMetadataHashByViewer = new ConcurrentHashMap<>();
    private final RelativeMoveTracker moveTracker = new RelativeMoveTracker();

    private final AtomicBoolean flushScheduled = new AtomicBoolean(false);
    private final AtomicLong updateSequence = new AtomicLong();
    private final Set<UUID> decimatedViewers = ConcurrentHashMap.newKeySet();
    private volatile boolean positionDirty;
    private volatile boolean metadataDirty;

    /**
     * Seam for tests that need a re-add to land inside the render handshake: called with {@code "rendered"}
     * right after a spawn marks the viewer rendered and with {@code "abandon"} right before an abandoned
     * spawn clears that mark. Always {@code null} in production.
     */
    volatile Consumer<String> handshakeHook;

    private volatile EntityPosition position;
    private volatile boolean visible = true;
    private volatile boolean visibilityLocked = false;
    private volatile boolean destroyed = false;
    private final AtomicBoolean retired = new AtomicBoolean(false);
    private final AtomicReference<Object> owner = new AtomicReference<>();

    protected AbstractVirtualEntity(VirtualEntityManager manager,
                                    int entityId,
                                    VirtualEntityType type,
                                    EntityPosition initialPosition) {
        this.manager = Objects.requireNonNull(manager, "manager cannot be null");
        this.bridge = manager.bridge();
        this.executor = manager.executor();
        this.spatialIndex = manager.spatialIndex();
        this.frameCoordinator = manager.frameCoordinator();
        this.entityId = entityId;
        this.entityUuid = UUID.randomUUID();
        this.type = Objects.requireNonNull(type, "type cannot be null");
        this.position = Objects.requireNonNull(initialPosition, "initialPosition cannot be null");
    }

    @Override
    public final int entityId() {
        return entityId;
    }

    @Override
    public final UUID entityUuid() {
        return entityUuid;
    }

    @Override
    public final VirtualEntityType type() {
        return type;
    }

    @Override
    public final EntityPosition position() {
        return position;
    }

    @Override
    public final void setPosition(EntityPosition newPosition) {
        if (destroyed || newPosition == null) {
            return;
        }
        if (applyPosition(newPosition)) {
            manager.markBudgetsDirty(logicalViewers);
        }
    }

    @Override
    public final void setPositionFast(EntityPosition newPosition) {
        if (destroyed || newPosition == null) {
            return;
        }
        applyPosition(newPosition);
    }

    private boolean applyPosition(EntityPosition newPosition) {
        EntityPosition current = this.position;
        if (current.equals(newPosition)) {
            return false;
        }
        boolean worldChanged = !current.worldId().equals(newPosition.worldId());
        this.position = newPosition;
        if (worldChanged) {
            moveTracker.reset();
        }
        this.positionDirty = true;
        scheduleFlush();
        return true;
    }

    @Override
    public final boolean isVisible() {
        return visible && !visibilityLocked && !destroyed;
    }

    @Override
    public final void setVisible(boolean visible) {
        if (destroyed || this.visible == visible) {
            return;
        }
        this.visible = visible;
        manager.markBudgetsDirty(logicalViewers);
    }

    @Override
    public final void lockVisibility() {
        if (destroyed || visibilityLocked) {
            return;
        }
        visibilityLocked = true;
        manager.markBudgetsDirty(logicalViewers);
    }

    @Override
    public final void unlockVisibility() {
        if (destroyed || !visibilityLocked) {
            return;
        }
        visibilityLocked = false;
        manager.markBudgetsDirty(logicalViewers);
    }

    @Override
    public final void addViewer(UUID playerId) {
        if (destroyed || playerId == null) {
            return;
        }
        if (logicalViewers.add(playerId)) {
            syncLogicalRegistration(playerId);
            manager.markBudgetDirty(playerId);
        }
    }

    @Override
    public final void removeViewer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        if (logicalViewers.remove(playerId)) {
            syncLogicalRegistration(playerId);
            pinnedViewers.remove(playerId);
            instanceBlacklist.remove(playerId);
            decimatedViewers.remove(playerId);
            despawnFor(playerId);
            manager.markBudgetDirty(playerId);
        }
    }

    /**
     * Makes the manager's per-viewer index agree with {@link #logicalViewers}. Concurrent add/remove calls for
     * one viewer can apply their index updates in the opposite order of their set updates; re-reading the set
     * after each update means the last updater to finish leaves the index matching it, so a quit finds every
     * entity that still holds state for the viewer.
     */
    private void syncLogicalRegistration(UUID playerId) {
        boolean logical;
        do {
            logical = logicalViewers.contains(playerId);
            if (logical) {
                manager.registerLogicalViewer(playerId, this);
            } else {
                manager.unregisterLogicalViewer(playerId, this);
            }
        } while (logical != logicalViewers.contains(playerId));
    }

    @Override
    public final Set<UUID> logicalViewers() {
        return Set.copyOf(logicalViewers);
    }

    @Override
    public final Set<UUID> renderedViewers() {
        return Set.copyOf(renderedViewers);
    }

    @Override
    public final void pinViewer(UUID playerId) {
        if (destroyed || playerId == null) {
            return;
        }
        if (pinnedViewers.add(playerId)) {
            manager.markBudgetDirty(playerId);
        }
    }

    @Override
    public final void unpinViewer(UUID playerId) {
        if (playerId != null && pinnedViewers.remove(playerId)) {
            manager.markBudgetDirty(playerId);
        }
    }

    public final boolean isPinnedFor(UUID playerId) {
        return playerId != null && pinnedViewers.contains(playerId);
    }

    @Override
    public final void setViewerBlacklisted(UUID playerId, boolean blacklisted) {
        if (playerId == null) {
            return;
        }
        boolean changed = blacklisted ? instanceBlacklist.add(playerId) : instanceBlacklist.remove(playerId);
        if (changed) {
            manager.markBudgetDirty(playerId);
        }
    }

    public final boolean isBlacklistedFor(UUID playerId) {
        return playerId != null && instanceBlacklist.contains(playerId);
    }

    public final boolean isDesiredFor(UUID playerId) {
        return playerId != null && desiredRenderedViewers.contains(playerId);
    }

    @Override
    public final boolean isDestroyed() {
        return destroyed;
    }

    /**
     * Opaque owner token (compared by identity) set through {@link VirtualEntityManager#claim}, or
     * {@code null} when unowned.
     */
    public final Object owner() {
        return owner.get();
    }

    /**
     * Assigns the owner when unset; claiming again with the same owner is a no-op.
     *
     * @throws IllegalStateException when a different owner already claimed this entity
     */
    public final void claimOwner(Object newOwner) {
        Objects.requireNonNull(newOwner, "owner cannot be null");
        if (!owner.compareAndSet(null, newOwner) && owner.get() != newOwner) {
            throw new IllegalStateException("Virtual entity " + entityId + " is already owned by another owner");
        }
    }

    @Override
    public final void destroy() {
        List<UUID> affectedRendered = retire();
        if (affectedRendered != null && !affectedRendered.isEmpty()) {
            Object removePacket = bridge.createRemoveEntitiesPacket(new int[]{entityId});
            List<Object> packets = List.of(removePacket);
            if (!frameCoordinator.addOrdered(affectedRendered, PacketPriority.CRITICAL, () -> packets)) {
                for (UUID viewerId : affectedRendered) {
                    frameCoordinator.pipelineFor(viewerId).schedule(() -> sendToViewer(viewerId, packets, PacketPriority.CRITICAL));
                }
            }
        }
    }

    /**
     * Marks the entity destroyed and clears all viewer state and manager registration exactly like
     * {@link #destroy()}, but sends nothing: the caller owns delivering the remove packet to the returned
     * viewers (used to batch removals per viewer).
     *
     * @return viewers that had the entity rendered, or {@code null} when it was already destroyed
     */
    public final List<UUID> retire() {
        if (!retired.compareAndSet(false, true)) {
            return null;
        }
        destroyed = true;
        List<UUID> affectedLogical = new ArrayList<>(logicalViewers);
        List<UUID> affectedRendered = new ArrayList<>(renderedViewers);
        logicalViewers.clear();
        desiredRenderedViewers.clear();
        pinnedViewers.clear();
        instanceBlacklist.clear();
        manager.unregisterEntity(this, affectedLogical);
        renderedViewers.clear();
        decimatedViewers.clear();
        lastPositionHashByViewer.clear();
        lastMetadataHashByViewer.clear();
        return affectedRendered;
    }

    protected final void markMetadataDirty() {
        if (destroyed) {
            return;
        }
        this.metadataDirty = true;
        scheduleFlush();
    }

    public final void spawnFor(UUID viewerId) {
        if (destroyed || viewerId == null) {
            return;
        }
        // A viewer that is desired but not rendered has no spawn in flight that is guaranteed to land (an earlier
        // one may have been skipped or abandoned), so it is recorded again; duplicates collapse on the rendered mark.
        if (!desiredRenderedViewers.add(viewerId) && renderedViewers.contains(viewerId)) {
            return;
        }
        if (destroyed || !logicalViewers.contains(viewerId)) {
            // Lost a race with destroy/removeViewer/quit: do not touch the pipeline of a viewer that is gone.
            desiredRenderedViewers.remove(viewerId);
            return;
        }
        Runnable task = () -> {
            if (destroyed || !desiredRenderedViewers.contains(viewerId)) {
                return;
            }
            if (!renderedViewers.add(viewerId)) {
                return;
            }
            handshake("rendered");
            if (!stillWanted(viewerId)) {
                abandonRender(viewerId);
                return;
            }
            List<Object> spawnPackets = bridge.coalesceBounded(
                    buildSpawnPackets(), frameCoordinator.trafficShaper().config().maxBundlePackets()
            );
            sendToViewer(viewerId, spawnPackets, PacketPriority.CRITICAL);
            lastPositionHashByViewer.put(viewerId, position.hashCode());
            lastMetadataHashByViewer.put(viewerId, metadataFingerprint());
        };
        if (frameCoordinator.isFrameOpen()) {
            frameCoordinator.addOrdered(List.of(viewerId), PacketPriority.CRITICAL, () -> {
                if (destroyed || !desiredRenderedViewers.contains(viewerId) || !renderedViewers.add(viewerId)) {
                    return List.of();
                }
                handshake("rendered");
                if (!stillWanted(viewerId)) {
                    abandonRender(viewerId);
                    return List.of();
                }
                lastPositionHashByViewer.put(viewerId, position.hashCode());
                lastMetadataHashByViewer.put(viewerId, metadataFingerprint());
                return buildSpawnPackets();
            });
        } else {
            frameCoordinator.pipelineFor(viewerId).schedule(task);
        }
    }

    /** Re-checked after {@code renderedViewers.add}: cleanup paths drop logical/desired state before rendered state. */
    private boolean stillWanted(UUID viewerId) {
        return !destroyed && logicalViewers.contains(viewerId) && desiredRenderedViewers.contains(viewerId);
    }

    private void handshake(String point) {
        Consumer<String> hook = handshakeHook;
        if (hook != null) {
            hook.accept(point);
        }
    }

    private void abandonRender(UUID viewerId) {
        handshake("abandon");
        renderedViewers.remove(viewerId);
        decimatedViewers.remove(viewerId);
        lastPositionHashByViewer.remove(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
        healIfWantedUnrendered(viewerId);
    }

    public final void despawnFor(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        boolean wasDesired = desiredRenderedViewers.remove(viewerId);
        if (!wasDesired && !renderedViewers.contains(viewerId)) {
            return;
        }
        if (frameCoordinator.isFrameOpen()) {
            frameCoordinator.addOrdered(List.of(viewerId), PacketPriority.CRITICAL, () ->
                    settleDespawn(viewerId) ? List.of(bridge.createRemoveEntitiesPacket(new int[]{entityId})) : List.of());
        } else {
            frameCoordinator.pipelineFor(viewerId).schedule(() -> {
                if (settleDespawn(viewerId)) {
                    sendToViewer(viewerId, List.of(bridge.createRemoveEntitiesPacket(new int[]{entityId})), PacketPriority.CRITICAL);
                }
            });
        }
    }

    /**
     * Decides at assembly time, from the current state, whether a recorded despawn still applies, and clears the
     * viewer's rendered state when it does. The despawn was recorded when the viewer was last unwanted, but
     * operations of different frames and threads assemble in no fixed order: the viewer may have been wanted
     * again since, and that spawn was skipped because the viewer was still marked rendered. Removing the entity
     * then would leave a wanted entity missing on the client with nothing left to restore it. So the wanted
     * check runs before the mark is cleared and again after it; a viewer wanted by then keeps the entity and its
     * mark, and only an unwanted viewer is sent the remove.
     *
     * @return {@code true} when the entity must be removed from the viewer's client
     */
    private boolean settleDespawn(UUID viewerId) {
        while (true) {
            if (stillWanted(viewerId) || !renderedViewers.remove(viewerId)) {
                return false;
            }
            if (!stillWanted(viewerId)) {
                break;
            }
            renderedViewers.add(viewerId);
            if (stillWanted(viewerId)) {
                return false;
            }
        }
        decimatedViewers.remove(viewerId);
        lastPositionHashByViewer.remove(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
        healIfWantedUnrendered(viewerId);
        return true;
    }

    /** A wanted viewer without a rendered mark is recalculated by the next budget drain, which records its spawn. */
    private void healIfWantedUnrendered(UUID viewerId) {
        if (stillWanted(viewerId) && !renderedViewers.contains(viewerId)) {
            manager.markBudgetDirty(viewerId);
        }
    }

    public final void clearViewerStateOnDisconnect(UUID viewerId) {
        logicalViewers.remove(viewerId);
        desiredRenderedViewers.remove(viewerId);
        renderedViewers.remove(viewerId);
        pinnedViewers.remove(viewerId);
        instanceBlacklist.remove(viewerId);
        decimatedViewers.remove(viewerId);
        lastPositionHashByViewer.remove(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
    }

    public final void clearRenderedOnWorldChange(UUID viewerId) {
        desiredRenderedViewers.remove(viewerId);
        renderedViewers.remove(viewerId);
        decimatedViewers.remove(viewerId);
        lastPositionHashByViewer.remove(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
    }

    public final boolean isRenderedFor(UUID viewerId) {
        return viewerId != null && renderedViewers.contains(viewerId);
    }

    private void scheduleFlush() {
        if (destroyed || renderedViewers.isEmpty()) {
            return;
        }
        // Preserve PacketFrame affinity: if caller opened a PacketFrame on this thread, record
        // directly into the frame so entity updates coalesce with particles in 1 bundle/viewer.
        if (frameCoordinator.isFrameOpen()) {
            flushDirty();
            return;
        }
        if (flushScheduled.compareAndSet(false, true)) {
            ExecutionMode mode = manager.executionMode();
            executor.execute(mode, this::flushDirty);
        }
    }

    private void flushDirty() {
        flushScheduled.set(false);
        if (destroyed) {
            return;
        }
        boolean flushPos = positionDirty;
        boolean flushMeta = metadataDirty;
        positionDirty = false;
        metadataDirty = false;
        if (!flushPos && !flushMeta) {
            return;
        }
        List<UUID> activeViewers = new ArrayList<>(renderedViewers);
        if (activeViewers.isEmpty()) {
            return;
        }

        EntityPosition posSnapshot = position;
        int posHash = posSnapshot.hashCode();
        int metaHash = metadataFingerprint();

        Object movePacket = flushPos ? moveTracker.buildMovePacket(bridge, entityId, posSnapshot) : null;
        List<Object> metaPackets = flushMeta ? buildDirtyMetadataPackets() : List.of();

        boolean framed = frameCoordinator.isFrameOpen();
        int maxBundle = frameCoordinator.trafficShaper().config().maxBundlePackets();
        Map<List<Object>, List<Object>> coalescedCache = framed ? null : new HashMap<>(4);
        long seq = updateSequence.incrementAndGet();
        ViewerBackpressure backpressure = frameCoordinator.trafficShaper().backpressure();

        for (UUID viewerId : activeViewers) {
            PlayerSnapshot snap = spatialIndex.point(viewerId);
            ViewerBackpressure.CongestionLevel level = backpressure.levelForHandle(snap == null ? null : snap.connectionHandle());
            if (level == ViewerBackpressure.CongestionLevel.RED || level == ViewerBackpressure.CongestionLevel.CRITICAL) {
                if (!backpressure.shouldRenderUpdate(level, seq)) {
                    decimatedViewers.add(viewerId);
                    continue;
                }
            }

            boolean needsResync = decimatedViewers.remove(viewerId);
            List<Object> viewerPackets = new ArrayList<>(4);
            if (!needsResync) {
                if (movePacket != null) {
                    Integer prevPos = lastPositionHashByViewer.get(viewerId);
                    if (prevPos == null || prevPos != posHash) {
                        viewerPackets.add(movePacket);
                        lastPositionHashByViewer.put(viewerId, posHash);
                    }
                }
                if (!metaPackets.isEmpty()) {
                    Integer prevMeta = lastMetadataHashByViewer.get(viewerId);
                    if (prevMeta == null || prevMeta != metaHash) {
                        viewerPackets.addAll(metaPackets);
                        lastMetadataHashByViewer.put(viewerId, metaHash);
                    }
                }
            } else {
                Integer prevPos = lastPositionHashByViewer.get(viewerId);
                if (prevPos == null || prevPos != posHash) {
                    viewerPackets.add(bridge.createPositionSyncPacket(
                            entityId, posSnapshot.x(), posSnapshot.y(), posSnapshot.z(),
                            posSnapshot.yaw(), posSnapshot.pitch()
                    ));
                    lastPositionHashByViewer.put(viewerId, posHash);
                }
                Integer prevMeta = lastMetadataHashByViewer.get(viewerId);
                if (prevMeta == null || prevMeta != metaHash) {
                    int recommendedInterp = backpressure.recommendedInterpolationTicks(level, 0);
                    viewerPackets.addAll(buildResyncMetadataPackets(recommendedInterp));
                    lastMetadataHashByViewer.put(viewerId, metaHash);
                }
            }
            if (viewerPackets.isEmpty()) {
                continue;
            }
            if (framed) {
                frameCoordinator.addOrdered(List.of(viewerId), PacketPriority.NORMAL, () -> viewerPackets);
            } else {
                List<Object> coalesced = coalescedCache.computeIfAbsent(
                        viewerPackets, list -> bridge.coalesceBounded(list, maxBundle)
                );
                frameCoordinator.pipelineFor(viewerId).schedule(
                        () -> sendToViewer(viewerId, coalesced, PacketPriority.NORMAL)
                );
            }
        }
    }

    private void sendToViewer(UUID viewerId, List<Object> packets, PacketPriority priority) {
        if (packets == null || packets.isEmpty()) {
            return;
        }
        PlayerSnapshot snapshot = spatialIndex.point(viewerId);
        Object handle = snapshot == null ? null : snapshot.connectionHandle();
        if (handle != null && bridge.isHandleConnected(handle)) {
            frameCoordinator.trafficShaper().deliverPreCoalesced(viewerId, handle, packets, priority);
        }
    }

    public boolean requiresDisplayProtocol() {
        return false;
    }

    protected abstract int metadataFingerprint();

    protected abstract List<Object> buildSpawnPackets();

    protected abstract List<Object> buildDirtyMetadataPackets();

    protected List<Object> buildResyncMetadataPackets(int recommendedInterpolationTicks) {
        return buildDirtyMetadataPackets();
    }
}
