package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.OrderedGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.RelativeMoveTracker;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Shared thread-safe virtual entity base with UUID-only viewer tracking, dirty-flag coalescing,
 * per-viewer state deduplication, and strict per-viewer FIFO packet ordering.
 * <p>
 * Plugins use the entity classes through {@link VirtualEntity}; the protected members and the members marked
 * {@code @ApiStatus.Internal} are for the engine and the version modules.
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
    /**
     * Per-viewer delivery order record. Entries survive despawn, abandoned spawns and world changes, because the
     * generation they carry must keep rising across respawns; they are removed on disconnect and destroy.
     */
    private final Map<UUID, ViewerDeliveryState> deliveryStates = new ConcurrentHashMap<>();
    /**
     * Serializes flushes with spawn builds: the position, per-viewer hashes and move bases of one flush or one
     * spawn are read and written as a unit, so a viewer's client position always matches its recorded base.
     * Leaf lock: nothing that takes another entity's lock runs under it. A {@link ReentrantLock} rather than a
     * monitor, because spawn builds run on virtual threads and a contended monitor pins the carrier on Java 21.
     */
    private final ReentrantLock flushLock = new ReentrantLock();

    private final AtomicBoolean flushScheduled = new AtomicBoolean(false);
    private final AtomicLong updateSequence = new AtomicLong();
    private final Set<UUID> decimatedViewers = ConcurrentHashMap.newKeySet();
    private volatile boolean positionDirty;
    private volatile boolean resyncPending;
    private volatile boolean metadataDirty;

    /**
     * Seam for tests that need a re-add to land inside the render handshake: called with {@code "rendered"}
     * right after a spawn marks the viewer rendered and with {@code "abandon"} right before an abandoned
     * spawn clears that mark, and with {@code "sync"} after a logical-registration sync read the viewer set but
     * before it updates the manager's index. Always {@code null} in production.
     */
    volatile Consumer<String> handshakeHook;

    /** Horizontal distance in blocks a moved entity covers before {@link #setPositionFast} ranks its viewers again. */
    public static final double RERANK_DISTANCE = 2.0d;

    private volatile EntityPosition position;
    private volatile EntityPosition rankedAt;
    private final AtomicBoolean rerankMarked = new AtomicBoolean(false);
    private volatile double renderRange;
    private volatile boolean visible = true;
    private volatile boolean visibilityLocked = false;
    private volatile boolean destroyed = false;
    private final AtomicBoolean retired = new AtomicBoolean(false);
    private final AtomicReference<ScopeId> owner;

    protected AbstractVirtualEntity(VirtualEntityManager manager,
                                    ScopeId owner,
                                    int entityId,
                                    VirtualEntityType type,
                                    EntityPosition initialPosition) {
        this.manager = Objects.requireNonNull(manager, "manager cannot be null");
        this.owner = new AtomicReference<>(Objects.requireNonNull(owner, "owner cannot be null"));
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
        Objects.requireNonNull(newPosition, "position cannot be null");
        if (destroyed) {
            return;
        }
        if (applyPosition(newPosition)) {
            manager.markBudgetsDirty(logicalViewers);
        }
    }

    @Override
    public final void setPositionFast(EntityPosition newPosition) {
        Objects.requireNonNull(newPosition, "position cannot be null");
        if (destroyed) {
            return;
        }
        if (applyPosition(newPosition)) {
            rerankIfMovedFar(newPosition);
        }
    }

    /**
     * Records the position the viewers were last ranked against; a later {@link #setPositionFast} re-ranks them
     * only once the entity has moved {@link #RERANK_DISTANCE} blocks horizontally from it.
     */
    @ApiStatus.Internal
    public final void markRanked(EntityPosition at) {
        rankedAt = at;
        rerankMarked.set(false);
    }

    /** Marks the logical viewers dirty once, until the next ranking, when the entity left its last-ranked spot. */
    private void rerankIfMovedFar(EntityPosition now) {
        EntityPosition ranked = rankedAt;
        if (ranked != null && ranked.sameWorld(now.worldId())) {
            double dx = now.x() - ranked.x();
            double dz = now.z() - ranked.z();
            if (dx * dx + dz * dz < RERANK_DISTANCE * RERANK_DISTANCE) {
                return;
            }
        }
        if (rerankMarked.compareAndSet(false, true)) {
            manager.markBudgetsDirty(logicalViewers);
        }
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
    public final double renderRange() {
        return renderRange;
    }

    @Override
    public final void setRenderRange(double blocks) {
        double next = Double.isNaN(blocks) || blocks <= 0.0d ? 0.0d : blocks;
        if (destroyed || next == renderRange) {
            return;
        }
        renderRange = next;
        manager.markBudgetsDirty(logicalViewers);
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
        Objects.requireNonNull(playerId, "playerId cannot be null");
        if (destroyed) {
            return;
        }
        if (logicalViewers.add(playerId)) {
            syncLogicalRegistration(playerId);
            manager.markBudgetDirty(playerId);
        }
    }

    @Override
    public final void removeViewer(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId cannot be null");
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
            handshake("sync");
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
        Objects.requireNonNull(playerId, "playerId cannot be null");
        if (destroyed) {
            return;
        }
        if (pinnedViewers.add(playerId)) {
            manager.markBudgetDirty(playerId);
        }
    }

    @Override
    public final void unpinViewer(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId cannot be null");
        if (pinnedViewers.remove(playerId)) {
            manager.markBudgetDirty(playerId);
        }
    }

    /**
     * Whether {@code playerId} is pinned by {@link #pinViewer}.
     *
     * @param playerId the player's UUID
     * @return {@code true} if pinned; {@code false} for {@code null}
     */
    public final boolean isPinnedFor(UUID playerId) {
        return playerId != null && pinnedViewers.contains(playerId);
    }

    @Override
    public final void setViewerBlacklisted(UUID playerId, boolean blacklisted) {
        Objects.requireNonNull(playerId, "playerId cannot be null");
        boolean changed = blacklisted ? instanceBlacklist.add(playerId) : instanceBlacklist.remove(playerId);
        if (changed) {
            manager.markBudgetDirty(playerId);
        }
    }

    /**
     * Whether {@code playerId} is hidden from this entity by {@link #setViewerBlacklisted}; the global blacklist
     * is separate.
     *
     * @param playerId the player's UUID
     * @return {@code true} if blacklisted for this entity; {@code false} for {@code null}
     */
    public final boolean isBlacklistedFor(UUID playerId) {
        return playerId != null && instanceBlacklist.contains(playerId);
    }

    @ApiStatus.Internal
    public final boolean isDesiredFor(UUID playerId) {
        return playerId != null && desiredRenderedViewers.contains(playerId);
    }

    @Override
    public final boolean isDestroyed() {
        return destroyed;
    }

    /** The scope that owns this entity, or {@link ScopeId#RUNTIME} when Eidos itself does. Never {@code null}. */
    public final ScopeId owner() {
        return owner.get();
    }

    /**
     * Atomically changes the owner from {@code from} to {@code to}.
     *
     * @return whether the owner was {@code from} and is now {@code to}
     */
    @ApiStatus.Internal
    public final boolean transferOwner(ScopeId from, ScopeId to) {
        Objects.requireNonNull(from, "from cannot be null");
        Objects.requireNonNull(to, "to cannot be null");
        return owner.compareAndSet(from, to);
    }

    @Override
    public final void destroy() {
        List<UUID> affectedRendered = retire();
        if (affectedRendered != null && !affectedRendered.isEmpty()) {
            if (frameCoordinator.isFrameOpen()) {
                int[] ids = {entityId};
                frameCoordinator.addOrderedRemoves(affectedRendered, () -> ids);
            } else {
                // Built on the drain thread: one remove per viewer naming every entity destroyed since the last drain.
                manager.queueRemoves(affectedRendered, entityId);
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
    @ApiStatus.Internal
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
        moveTracker.clear();
        lastMetadataHashByViewer.clear();
        deliveryStates.clear();
        return affectedRendered;
    }

    protected final void markMetadataDirty() {
        if (destroyed) {
            return;
        }
        this.metadataDirty = true;
        scheduleFlush();
    }

    @ApiStatus.Internal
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
            SpawnGate spawnGate = new SpawnGate();
            List<Object> spawnPackets = bridge.coalesceBounded(
                    buildAnchoredSpawn(viewerId, spawnGate), frameCoordinator.trafficShaper().config().maxBundlePackets()
            );
            sendToViewer(viewerId, spawnPackets, PacketPriority.CRITICAL);
            spawnGate.admit(viewerId, spawnPackets);
        };
        if (frameCoordinator.isFrameOpen()) {
            SpawnGate spawnGate = new SpawnGate();
            frameCoordinator.addOrdered(List.of(viewerId), PacketPriority.CRITICAL, () -> {
                if (destroyed || !desiredRenderedViewers.contains(viewerId) || !renderedViewers.add(viewerId)) {
                    return List.of();
                }
                handshake("rendered");
                if (!stillWanted(viewerId)) {
                    abandonRender(viewerId);
                    return List.of();
                }
                return buildAnchoredSpawn(viewerId, spawnGate);
            }, spawnGate);
        } else {
            frameCoordinator.pipelineFor(viewerId).schedule(task);
        }
    }

    /**
     * Builds the spawn from one read of the position and records that position as the viewer's client state:
     * the move base and the position hash. Flushes skip a rendered viewer until this has run and take the same
     * lock, so every later move is computed from exactly the position the spawn placed.
     */
    private List<Object> buildAnchoredSpawn(UUID viewerId, SpawnGate gate) {
        flushLock.lock();
        try {
            handshake("anchoring");
            EntityPosition at = position;
            moveTracker.anchor(viewerId, at);
            lastPositionHashByViewer.put(viewerId, at.hashCode());
            lastMetadataHashByViewer.put(viewerId, metadataFingerprint());
            ViewerDeliveryState state = deliveryStates.computeIfAbsent(viewerId, ignored -> new ViewerDeliveryState());
            gate.bind(state, state.beginIncarnation());
            if (spatialIndex.point(viewerId) == null) {
                // Quit leaves the spatial index before entities clear their viewer state, so a quit that cleared
                // it after the caller's checks but before the writes above is seen here: drop them again.
                forgetAnchor(viewerId);
            }
            return buildSpawnPackets(at);
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * Tells the viewer's {@link ViewerDeliveryState} when the spawn of one incarnation is about to be sent, on the
     * viewer's pipeline. Bound by the spawn build, which runs before the gate is judged.
     */
    private static final class SpawnGate implements OrderedGate {
        private volatile ViewerDeliveryState state;
        private volatile long generation;

        void bind(ViewerDeliveryState state, long generation) {
            this.generation = generation;
            this.state = state;
        }

        @Override
        public List<Object> admit(UUID viewer, List<Object> packets) {
            ViewerDeliveryState bound = state;
            if (bound != null) {
                bound.spawnDelivered(generation);
            }
            return null;
        }
    }

    /**
     * Asks for the viewer's full metadata to be sent again by a later flush, after its pipeline dropped an
     * update that arrived out of order.
     */
    private void requestMetadataResend(UUID viewerId) {
        flushLock.lock();
        try {
            if (destroyed || !renderedViewers.contains(viewerId)) {
                return;
            }
            decimatedViewers.add(viewerId);
            lastMetadataHashByViewer.remove(viewerId);
            resyncPending = true;
        } finally {
            flushLock.unlock();
        }
        if (flushScheduled.compareAndSet(false, true)) {
            manager.markEntityDirty(this);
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
        moveTracker.forget(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
        healIfWantedUnrendered(viewerId);
    }

    @ApiStatus.Internal
    public final void despawnFor(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        boolean wasDesired = desiredRenderedViewers.remove(viewerId);
        if (!wasDesired && !renderedViewers.contains(viewerId)) {
            return;
        }
        if (frameCoordinator.isFrameOpen()) {
            frameCoordinator.addOrderedRemoves(List.of(viewerId), () ->
                    settleDespawn(viewerId) ? new int[]{entityId} : new int[0]);
        } else {
            manager.queueDespawn(viewerId, this);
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
    @ApiStatus.Internal
    public final boolean settleDespawn(UUID viewerId) {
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
        moveTracker.forget(viewerId);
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

    @ApiStatus.Internal
    public final void clearViewerStateOnDisconnect(UUID viewerId) {
        logicalViewers.remove(viewerId);
        desiredRenderedViewers.remove(viewerId);
        renderedViewers.remove(viewerId);
        pinnedViewers.remove(viewerId);
        instanceBlacklist.remove(viewerId);
        decimatedViewers.remove(viewerId);
        forgetAnchor(viewerId);
    }

    /** Drops what a spawn build records for the viewer: the move base, both hashes and the delivery record. */
    private void forgetAnchor(UUID viewerId) {
        lastPositionHashByViewer.remove(viewerId);
        moveTracker.forget(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
        deliveryStates.remove(viewerId);
    }

    @ApiStatus.Internal
    public final void clearRenderedOnWorldChange(UUID viewerId) {
        desiredRenderedViewers.remove(viewerId);
        renderedViewers.remove(viewerId);
        decimatedViewers.remove(viewerId);
        lastPositionHashByViewer.remove(viewerId);
        moveTracker.forget(viewerId);
        lastMetadataHashByViewer.remove(viewerId);
    }

    /** Viewers this entity keeps a delivery order record for; zero once they quit and after destroy. */
    final int deliveryStateCount() {
        return deliveryStates.size();
    }

    /** The viewer's current spawn generation, or {@code 0} without a record. */
    final long deliveryGeneration(UUID viewerId) {
        ViewerDeliveryState state = deliveryStates.get(viewerId);
        if (state == null) {
            return 0L;
        }
        flushLock.lock();
        try {
            return state.generation();
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * Whether the entity is currently spawned for {@code playerId}.
     *
     * @param viewerId the player's UUID
     * @return {@code true} if rendered for that player; {@code false} for {@code null}
     */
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
        // Unframed changes leave with the manager's shared drain, which flushes every dirty entity inside one frame so a
        // viewer gets one bundle for all of them. The flag dedups: the entity is queued once until it is flushed.
        if (flushScheduled.compareAndSet(false, true)) {
            manager.markEntityDirty(this);
        }
    }

    /** Flushes pending position and metadata changes into the frame open on the calling thread. */
    @ApiStatus.Internal
    public final void flushPending() {
        flushDirty();
    }

    private void flushDirty() {
        flushScheduled.set(false);
        if (destroyed) {
            return;
        }
        // One flush at a time per entity: the position read, the per-viewer decisions and the move bases they
        // update are a unit. Two overlapping flushes could otherwise build moves from the same base, or build
        // a move back to an older position after a newer one.
        flushLock.lock();
        try {
            flushDirtyLocked();
        } finally {
            flushLock.unlock();
        }
    }

    private void flushDirtyLocked() {
        boolean flushPos = positionDirty;
        boolean flushMeta = metadataDirty;
        boolean retryResync = resyncPending;
        positionDirty = false;
        metadataDirty = false;
        resyncPending = false;
        if (!flushPos && !flushMeta && !retryResync) {
            return;
        }
        List<UUID> activeViewers = new ArrayList<>(renderedViewers);
        if (activeViewers.isEmpty()) {
            return;
        }

        EntityPosition posSnapshot = position;
        int posHash = posSnapshot.hashCode();
        int metaHash = metadataFingerprint();

        RelativeMoveTracker.Batch moves = moveTracker.begin(bridge, entityId, posSnapshot, flushPos);
        List<Object> metaPackets = flushMeta ? buildDirtyMetadataPackets() : List.of();

        long seq = updateSequence.incrementAndGet();
        ViewerBackpressure backpressure = frameCoordinator.trafficShaper().backpressure();
        boolean anyDecimated = false;
        boolean decimate = frameCoordinator.trafficShaper().config().decimateEntityUpdates();

        for (UUID viewerId : activeViewers) {
            Integer prevPos = lastPositionHashByViewer.get(viewerId);
            if (prevPos == null) {
                continue; // its spawn has not been built yet and will carry the current state
            }
            ViewerBackpressure.CongestionLevel level = ViewerBackpressure.CongestionLevel.GREEN;
            if (decimate) {
                PlayerSnapshot snap = spatialIndex.point(viewerId);
                level = backpressure.levelForHandle(snap == null ? null : snap.connectionHandle());
            }
            if (level == ViewerBackpressure.CongestionLevel.RED || level == ViewerBackpressure.CongestionLevel.CRITICAL) {
                if (!backpressure.shouldRenderUpdate(level, seq)) {
                    decimatedViewers.add(viewerId);
                    anyDecimated = true;
                    continue;
                }
            }

            boolean needsResync = decimatedViewers.remove(viewerId);
            List<Object> viewerPackets = new ArrayList<>(4);
            boolean hasMove = false;
            boolean moveRelative = false;
            if (!needsResync) {
                if (flushPos && prevPos != posHash) {
                    Object move = moves.packetFor(viewerId);
                    if (move != null) {
                        viewerPackets.add(move);
                        hasMove = true;
                        moveRelative = moves.isRelative(move);
                    }
                    lastPositionHashByViewer.put(viewerId, posHash);
                }
                if (!metaPackets.isEmpty()) {
                    Integer prevMeta = lastMetadataHashByViewer.get(viewerId);
                    if (prevMeta == null || prevMeta != metaHash) {
                        viewerPackets.addAll(metaPackets);
                        lastMetadataHashByViewer.put(viewerId, metaHash);
                    }
                }
            } else {
                if (prevPos != posHash) {
                    viewerPackets.add(moves.syncFor(viewerId));
                    hasMove = true;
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
            boolean hasMeta = viewerPackets.size() > (hasMove ? 1 : 0);
            OrderedGate gate = deliveryGate(viewerId, hasMove, moveRelative, hasMeta, posSnapshot);
            frameCoordinator.addOrdered(List.of(viewerId), PacketPriority.NORMAL, () -> viewerPackets, gate);
        }
        if (anyDecimated) {
            // A skipped viewer is only caught up by a later flush; without further changes none would come.
            resyncPending = true;
            if (flushScheduled.compareAndSet(false, true)) {
                manager.markEntityDirty(this);
            }
        }
    }

    /**
     * Stamps the op being recorded for {@code viewerId} with the next move and metadata sequence of that viewer
     * (called under {@link #flushLock}, so stamps follow build order) and returns the gate that judges it on the
     * viewer's pipeline, or {@code null} when the op carries neither.
     */
    private OrderedGate deliveryGate(UUID viewerId, boolean hasMove, boolean moveRelative, boolean hasMeta,
                                     EntityPosition target) {
        ViewerDeliveryState state = deliveryStates.get(viewerId);
        if (state == null || !(hasMove || hasMeta)) {
            return null;
        }
        return new DeliveryGate(viewerId, state, state.generation(),
                hasMove ? state.nextMoveSeq() : 0L, hasMeta ? state.nextMetaSeq() : 0L,
                moveRelative, hasMove ? 1 : 0, target);
    }

    /**
     * Judges one recorded update on the viewer's pipeline. The op's packets are the move (when stamped) followed
     * by its metadata packets. A stale move or metadata is dropped; a delta whose predecessor never reached the
     * client is replaced by an absolute position to its own target; dropped metadata is sent again in full by a
     * later flush.
     * <p>
     * The move base needs no correction: recording a move already set the viewer's base to the encoding of its
     * target, and a client given the absolute position there decodes every later delta to the same point as a
     * client that received the original delta.
     */
    private final class DeliveryGate implements OrderedGate {
        private final UUID viewerId;
        private final ViewerDeliveryState state;
        private final long gen;
        private final long moveSeq;
        private final long metaSeq;
        private final boolean moveRelative;
        private final int firstMeta;
        private final EntityPosition target;

        private DeliveryGate(UUID viewerId, ViewerDeliveryState state, long gen, long moveSeq, long metaSeq,
                             boolean moveRelative, int firstMeta, EntityPosition target) {
            this.viewerId = viewerId;
            this.state = state;
            this.gen = gen;
            this.moveSeq = moveSeq;
            this.metaSeq = metaSeq;
            this.moveRelative = moveRelative;
            this.firstMeta = firstMeta;
            this.target = target;
        }

        @Override
        public List<Object> admit(UUID viewer, List<Object> packets) {
            int verdict = state.admit(gen, moveSeq, metaSeq, moveRelative);
            if (verdict == 0) {
                return null;
            }
            boolean keepMove = moveSeq > 0L && (verdict & ViewerDeliveryState.DROP_MOVE) == 0;
            boolean keepMeta = metaSeq > 0L && (verdict & ViewerDeliveryState.DROP_METADATA) == 0;
            List<Object> out = new ArrayList<>(packets.size());
            if (keepMove) {
                if ((verdict & ViewerDeliveryState.SYNC_MOVE) != 0) {
                    out.add(bridge.createPositionSyncPacket(entityId, target.x(), target.y(), target.z(),
                            target.yaw(), target.pitch()));
                } else {
                    out.add(packets.get(0));
                }
            }
            if (keepMeta) {
                out.addAll(packets.subList(firstMeta, packets.size()));
            } else if (metaSeq > 0L && (verdict & ViewerDeliveryState.STALE_GENERATION) == 0) {
                requestMetadataResend(viewerId);
            }
            return out;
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

    /**
     * Whether viewers need a 1.19.4 or newer client to see this entity.
     *
     * @return {@code true} for display entities
     */
    public boolean requiresDisplayProtocol() {
        return false;
    }

    protected abstract int metadataFingerprint();

    protected abstract List<Object> buildSpawnPackets(EntityPosition at);

    protected abstract List<Object> buildDirtyMetadataPackets();

    protected List<Object> buildResyncMetadataPackets(int recommendedInterpolationTicks) {
        return buildDirtyMetadataPackets();
    }
}
