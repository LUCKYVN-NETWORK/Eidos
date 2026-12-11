package me.stella.eidos.runtime.tracking;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.EngineExecutor;
import org.jetbrains.annotations.ApiStatus;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.platform.spatial.ViewerChunkTracker;
import me.stella.eidos.runtime.entity.AbstractVirtualEntity;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.Transform;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Centralized virtual entity lifecycle, distance-budget culling, and targeted cleanup manager.
 * Operates exclusively on UUIDs and {@link PlayerSpatialIndex} snapshots (zero off-thread Bukkit calls).
 */
public final class VirtualEntityManager {

    /** Squared-distance factor for entities already rendered: a newcomer must be roughly 10% closer to displace one. */
    private static final double INCUMBENT_DISTANCE_FACTOR = 0.826;
    private static final long DRAIN_INTERVAL_NANOS = 50_000_000L;

    private record RankedEntity(AbstractVirtualEntity entity, boolean pinned, double distanceSq)
            implements Comparable<RankedEntity> {
        @Override
        public int compareTo(RankedEntity other) {
            int pinCmp = Boolean.compare(other.pinned, this.pinned);
            if (pinCmp != 0) {
                return pinCmp;
            }
            return Double.compare(this.distanceSq, other.distanceSq);
        }
    }

    private final PlatformBridge bridge;
    private final EngineExecutor executor;
    private final PlayerSpatialIndex spatialIndex;
    private final PacketFrameCoordinator frameCoordinator;
    private final ClientProtocolGate protocolGate;
    private final VirtualEntityIdAllocator idAllocator;

    private final ConcurrentHashMap<Integer, AbstractVirtualEntity> activeEntities = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<AbstractVirtualEntity>> playerLogicalViews = new ConcurrentHashMap<>();
    private final Set<UUID> globalViewerBlacklist = ConcurrentHashMap.newKeySet();

    private final Set<UUID> dirtyBudgets = ConcurrentHashMap.newKeySet();
    /** Where each viewer stood when it was last ranked; a snapshot that moved it 2 blocks marks it dirty. */
    private final ConcurrentHashMap<UUID, PlayerSnapshot> lastRankedAt = new ConcurrentHashMap<>();
    /** Ids of destroyed entities whose remove packet is still owed to a viewer; sent as one packet per viewer by the drain. */
    private final ConcurrentHashMap<UUID, ConcurrentLinkedQueue<Integer>> pendingRemoves = new ConcurrentHashMap<>();
    /** Entities a viewer stopped wanting; each is settled when the drain assembles the viewer's remove packet. */
    private final ConcurrentHashMap<UUID, Set<AbstractVirtualEntity>> pendingDespawns = new ConcurrentHashMap<>();
    /** Entities with an unflushed position or metadata change; the drain flushes them inside its frame. */
    private final Set<AbstractVirtualEntity> dirtyEntities = ConcurrentHashMap.newKeySet();
    /** Ids the last drain took from {@link #pendingRemoves} for its frame; sent again at shutdown in case the frame never ran. */
    private final ConcurrentHashMap<UUID, List<Integer>> inFlightRemoves = new ConcurrentHashMap<>();
    private final AtomicBoolean drainScheduled =new AtomicBoolean(false);
    /** Set while a tick-end callback is wired to {@link #onTickEnd()}; main-thread requests then wait for it. */
    private volatile boolean tickAligned;
    private final AtomicBoolean drainAtTickEnd = new AtomicBoolean(false);
    private volatile long lastDrainStartNanos = System.nanoTime() - DRAIN_INTERVAL_NANOS;

    private volatile int clientViewLimit;
    private volatile double renderRange;
    private volatile boolean vanillaRange;
    private final EntityTrackingRanges trackingRanges = new EntityTrackingRanges();
    private volatile ExecutionMode executionMode;
    /** Set by {@link #despawnAll()}: nothing can be created afterwards. */
    private volatile boolean stopped;

    public VirtualEntityManager(PlatformBridge bridge,
                                EngineExecutor executor,
                                PlayerSpatialIndex spatialIndex,
                                PacketFrameCoordinator frameCoordinator,
                                ClientProtocolGate protocolGate,
                                int clientViewLimit,
                                ExecutionMode executionMode) {
        this(bridge, executor, spatialIndex, frameCoordinator, protocolGate, clientViewLimit, 0.0d, executionMode);
    }

    /**
     * @param renderRange horizontal distance in blocks beyond which an unpinned entity is not sent to a viewer;
     *                    {@code 0} or below is unlimited
     */
    public VirtualEntityManager(PlatformBridge bridge,
                                EngineExecutor executor,
                                PlayerSpatialIndex spatialIndex,
                                PacketFrameCoordinator frameCoordinator,
                                ClientProtocolGate protocolGate,
                                int clientViewLimit,
                                double renderRange,
                                ExecutionMode executionMode) {
        this.renderRange = normalizeRange(renderRange);
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.frameCoordinator = Objects.requireNonNull(frameCoordinator, "frameCoordinator cannot be null");
        this.protocolGate = Objects.requireNonNull(protocolGate, "protocolGate cannot be null");
        this.idAllocator = new VirtualEntityIdAllocator(bridge);
        this.clientViewLimit = Math.max(0, clientViewLimit);
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
    }

    @ApiStatus.Internal
    public PlatformBridge bridge() {
        return bridge;
    }

    @ApiStatus.Internal
    public EngineExecutor executor() {
        return executor;
    }

    @ApiStatus.Internal
    public PlayerSpatialIndex spatialIndex() {
        return spatialIndex;
    }

    @ApiStatus.Internal
    public PacketFrameCoordinator frameCoordinator() {
        return frameCoordinator;
    }

    /** Most unpinned entities shown to one viewer at a time; {@code 0} when there is no cap. */
    public int clientViewLimit() {
        return clientViewLimit;
    }

    /**
     * Caps the unpinned entities shown to one viewer, nearest first; {@code 0} or below removes the cap, so every
     * entity in range is shown as vanilla tracking would. A cap hides entities that are in range.
     */
    public void setClientViewLimit(int clientViewLimit) {
        this.clientViewLimit = Math.max(0, clientViewLimit);
        markBudgetsDirty(playerLogicalViews.keySet());
    }

    /**
     * Horizontal render range in blocks that applies to every entity without its own range: {@code 0} when
     * unlimited, {@link Double#NaN} in vanilla mode (see {@link #useVanillaRenderRange()}).
     */
    public double renderRange() {
        return vanillaRange ? Double.NaN : renderRange;
    }

    /** Whether each entity uses the tracking range of its type, limited by the viewer's send view distance. */
    public boolean isVanillaRenderRange() {
        return vanillaRange;
    }

    /** The per-type tracking ranges used in vanilla mode; load them from the server's spigot configuration. */
    public EntityTrackingRanges trackingRanges() {
        return trackingRanges;
    }

    /**
     * Sets the horizontal distance in blocks beyond which an unpinned entity is not sent to a viewer
     * ({@code 0} or below, NaN or infinite: unlimited) and re-ranks every viewer. The same distance applies to
     * every entity and is not limited by the viewer's send view distance.
     */
    public void setRenderRange(double renderRange) {
        double next = normalizeRange(renderRange);
        if (next != this.renderRange || vanillaRange) {
            this.renderRange = next;
            this.vanillaRange = false;
            markBudgetsDirty(playerLogicalViews.keySet());
        }
    }

    /**
     * Applies the range vanilla entity tracking uses: the range of the entity's type in its world (see
     * {@link #trackingRanges()}), at most the viewer's send view distance in blocks, and re-ranks every viewer.
     */
    public void useVanillaRenderRange() {
        if (!vanillaRange) {
            this.vanillaRange = true;
            markBudgetsDirty(playerLogicalViews.keySet());
        }
    }

    /**
     * The range in blocks within which {@code entity} is shown to the viewer, {@code 0} for unlimited. The
     * entity's own range replaces the type range, and either is limited by the viewer's send view distance in
     * vanilla mode; an infinite own range is unlimited, and a global number is used as configured.
     */
    private double rangeFor(AbstractVirtualEntity entity, EntityPosition pos, PlayerSnapshot viewer) {
        double own = entity.renderRange();
        if (Double.isInfinite(own)) {
            return 0.0d;
        }
        boolean vanilla = vanillaRange;
        double base;
        if (own > 0.0d) {
            base = own;
        } else if (vanilla) {
            base = trackingRanges.rangeFor(pos.worldId(), entity.type());
        } else {
            return renderRange;
        }
        if (!vanilla) {
            return base;
        }
        int sendDistance = viewer.sendViewDistance();
        if (sendDistance <= 0) {
            return Math.max(0.0d, base);
        }
        double cap = sendDistance * 16.0d;
        return base > 0.0d ? Math.min(base, cap) : cap;
    }

    private static double normalizeRange(double range) {
        return Double.isNaN(range) || Double.isInfinite(range) || range <= 0.0d ? 0.0d : range;
    }

    public ExecutionMode executionMode() {
        return executionMode;
    }

    public void setExecutionMode(ExecutionMode executionMode) {
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
    }

    public int activeCount() {
        return activeEntities.size();
    }

    /**
     * Creates an armor stand owned by {@code owner}. The owner is set before the entity is registered, so it is
     * never visible unowned.
     *
     * @throws IllegalStateException after {@link #despawnAll()}; nothing is registered
     */
    @ApiStatus.Internal
    public VirtualArmorStandEntity createArmorStand(ScopeId owner, EntityPosition position, ArmorStandState state) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(state, "state cannot be null");
        requireRunning();
        return register(new VirtualArmorStandEntity(this, owner, idAllocator.nextId(), position, state));
    }

    /**
     * Creates a display owned by {@code owner} that shows {@code content} from its first spawn.
     *
     * @throws IllegalStateException after {@link #despawnAll()}; nothing is registered
     */
    @ApiStatus.Internal
    public VirtualDisplayEntity createDisplay(ScopeId owner,
                                              EntityPosition position,
                                              VirtualDisplayEntity.Content content,
                                              Transform transform,
                                              DisplayAppearance appearance) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(content, "content cannot be null");
        requireRunning();
        return register(new VirtualDisplayEntity(
                this, owner, idAllocator.nextId(), content, position, transform, appearance
        ));
    }

    /**
     * Creates a dropped-item entity owned by {@code owner}.
     *
     * @throws IllegalStateException after {@link #despawnAll()}; nothing is registered
     */
    @ApiStatus.Internal
    public VirtualItemEntity createItem(ScopeId owner, EntityPosition position, ItemStack item, boolean gravity) {
        Objects.requireNonNull(owner, "owner cannot be null");
        requireRunning();
        return register(new VirtualItemEntity(this, owner, idAllocator.nextId(), position, item, gravity));
    }

    private void requireRunning() {
        if (stopped) {
            throw new IllegalStateException("Virtual entity manager is stopped; no new entities");
        }
    }

    /**
     * Makes {@code entity} visible to the manager. A manager that stopped while this ran has already swept (or
     * will sweep) the map, so the flag is read again after the put: despawnAll sets it before it sweeps, hence an
     * entity put after the sweep always observes it here and is destroyed instead of left behind.
     */
    private <E extends AbstractVirtualEntity> E register(E entity) {
        activeEntities.put(entity.entityId(), entity);
        if (stopped) {
            entity.destroy();
            throw new IllegalStateException("Virtual entity manager is stopped; no new entities");
        }
        return entity;
    }

    /** Live entities owned by {@code owner}. */
    @ApiStatus.Internal
    public int countOwnedBy(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        int count = 0;
        for (AbstractVirtualEntity entity : activeEntities.values()) {
            if (entity.owner() == owner && !entity.isDestroyed()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Destroys every active entity owned by {@code owner}, with the same end state as
     * {@link AbstractVirtualEntity#destroy()} per entity, but sends one batched remove packet per
     * affected viewer. Entities of other owners are untouched.
     *
     * @return number of entities destroyed
     */
    @ApiStatus.Internal
    public int destroyOwnedBy(ScopeId owner) {
        return destroyOwnedBy(owner, false);
    }

    /**
     * Like {@link #destroyOwnedBy(ScopeId)}. With {@code immediate}, the remove packets are sent on the calling
     * thread instead of each viewer's pipeline, as {@link #despawnAll()} does: use it when the runtime is
     * about to stop and queued pipeline work may never run.
     */
    @ApiStatus.Internal
    public int destroyOwnedBy(ScopeId owner, boolean immediate) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Map<UUID, List<Integer>> idsByViewer = new HashMap<>();
        if (immediate) {
            takePendingRemoves(idsByViewer);
        }
        int destroyed = 0;
        for (AbstractVirtualEntity entity : activeEntities.values()) {
            if (entity.owner() != owner) {
                continue;
            }
            List<UUID> rendered = entity.retire();
            if (rendered == null) {
                continue;
            }
            destroyed++;
            for (UUID viewerId : rendered) {
                idsByViewer.computeIfAbsent(viewerId, ignored -> new ArrayList<>()).add(entity.entityId());
            }
        }
        for (Map.Entry<UUID, List<Integer>> entry : idsByViewer.entrySet()) {
            UUID viewerId = entry.getKey();
            int[] ids = entry.getValue().stream().mapToInt(Integer::intValue).toArray();
            if (immediate) {
                PlayerSnapshot point = spatialIndex.point(viewerId);
                Object handle = point == null ? null : point.connectionHandle();
                if (handle != null && bridge.isHandleConnected(handle)) {
                    bridge.sendPacketToHandle(handle, bridge.createRemoveEntitiesPacket(ids));
                }
                continue;
            }
            if (!frameCoordinator.addOrderedRemoves(List.of(viewerId), () -> ids)) {
                List<Object> packets = List.of(bridge.createRemoveEntitiesPacket(ids));
                frameCoordinator.pipelineFor(viewerId).schedule(() -> deliverRemove(viewerId, packets));
            }
        }
        return destroyed;
    }

    private void deliverRemove(UUID viewerId, List<Object> packets) {
        PlayerSnapshot snapshot = spatialIndex.point(viewerId);
        Object handle = snapshot == null ? null : snapshot.connectionHandle();
        if (handle != null && bridge.isHandleConnected(handle)) {
            frameCoordinator.trafficShaper().deliverPreCoalesced(viewerId, handle, packets, PacketPriority.CRITICAL);
        }
    }

    public void setGlobalViewerBlacklisted(UUID playerId, boolean blacklisted) {
        if (playerId == null) {
            return;
        }
        boolean changed = blacklisted ? globalViewerBlacklist.add(playerId) : globalViewerBlacklist.remove(playerId);
        if (changed) {
            markBudgetDirty(playerId);
        }
    }

    /** Whether {@code playerId} is a logical viewer of at least one entity. */
    @ApiStatus.Internal
    public boolean hasLogicalViews(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Set<AbstractVirtualEntity> logical = playerLogicalViews.get(playerId);
        return logical != null && !logical.isEmpty();
    }

    public boolean isGlobalViewerBlacklisted(UUID playerId) {
        return playerId != null && globalViewerBlacklist.contains(playerId);
    }

    @ApiStatus.Internal
    public void registerLogicalViewer(UUID playerId, AbstractVirtualEntity entity) {
        // Atomic per key: a concurrent unregister cannot drop the set between its lookup and this add.
        playerLogicalViews.compute(playerId, (ignored, set) -> {
            Set<AbstractVirtualEntity> target = set != null ? set : ConcurrentHashMap.newKeySet();
            target.add(entity);
            return target;
        });
    }

    @ApiStatus.Internal
    public void unregisterLogicalViewer(UUID playerId, AbstractVirtualEntity entity) {
        playerLogicalViews.computeIfPresent(playerId, (ignored, set) -> {
            set.remove(entity);
            return set.isEmpty() ? null : set;
        });
    }

    @ApiStatus.Internal
    public void unregisterEntity(AbstractVirtualEntity entity, Collection<UUID> logicalViewers) {
        activeEntities.remove(entity.entityId(), entity);
        for (UUID viewerId : logicalViewers) {
            unregisterLogicalViewer(viewerId, entity);
        }
    }

    @ApiStatus.Internal
    public void recalculateForViewers(Collection<UUID> viewerIds) {
        markBudgetsDirty(viewerIds);
    }

    /**
     * Queues a render-budget recalculation for {@code viewerId} on the async lane. Requests arriving while a
     * drain is pending coalesce, and drains start at most once per 50 ms.
     */
    @ApiStatus.Internal
    public void markBudgetDirty(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        dirtyBudgets.add(viewerId);
        requestDrain();
    }

    /** Number of viewers with a recorded ranking position; zero once every viewer has quit. */
    @ApiStatus.Internal
    public int rankedViewerCount() {
        return lastRankedAt.size();
    }

    /**
     * Marks dirty every viewer of virtual entities that is in another world, or at least
     * {@link AbstractVirtualEntity#RERANK_DISTANCE} blocks horizontally from where it was last ranked, in
     * {@code snapshot}. Called after each spatial refresh, off the main thread; costs O(viewers).
     */
    @ApiStatus.Internal
    public void onSnapshotPublished(PlayerSpatialIndex.WorldSpatialSnapshot snapshot) {
        List<UUID> moved = null;
        for (UUID viewerId : playerLogicalViews.keySet()) {
            PlayerSnapshot now = snapshot.point(viewerId);
            if (now == null) {
                continue;
            }
            PlayerSnapshot before = lastRankedAt.get(viewerId);
            if (before != null && before.worldId().equals(now.worldId())) {
                double dx = now.x() - before.x();
                double dz = now.z() - before.z();
                if (dx * dx + dz * dz < AbstractVirtualEntity.RERANK_DISTANCE * AbstractVirtualEntity.RERANK_DISTANCE) {
                    continue;
                }
            }
            if (moved == null) {
                moved = new ArrayList<>();
            }
            moved.add(viewerId);
        }
        if (moved != null) {
            markBudgetsDirty(moved);
        }
    }

    @ApiStatus.Internal
    public void markBudgetsDirty(Collection<UUID> viewerIds) {
        if (viewerIds == null || viewerIds.isEmpty()) {
            return;
        }
        for (UUID viewerId : viewerIds) {
            if (viewerId != null) {
                dirtyBudgets.add(viewerId);
            }
        }
        requestDrain();
    }

    /**
     * Makes drain requests issued on the server main thread wait for {@link #onTickEnd()}, so every change the
     * main thread makes within one tick is drained together. Call only once something invokes {@code onTickEnd()}
     * at the end of each server tick. Requests from other threads are not affected.
     */
    @ApiStatus.Internal
    public void enableTickAlignedDrains() {
        tickAligned = true;
    }

    /** Returns to starting drains as soon as they are requested, and starts one for any request still waiting. */
    @ApiStatus.Internal
    public void disableTickAlignedDrains() {
        tickAligned = false;
        if (drainAtTickEnd.compareAndSet(true, false)) {
            startDrain();
        }
    }

    /** Starts the drain for changes the main thread requested during the tick that just ended. */
    @ApiStatus.Internal
    public void onTickEnd() {
        if (drainAtTickEnd.compareAndSet(true, false)) {
            startDrain();
        }
    }

    private void requestDrain() {
        if (tickAligned && executor.isMainThread()) {
            drainAtTickEnd.set(true);
            return;
        }
        startDrain();
    }

    private void startDrain() {
        if (!drainScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            long wait = DRAIN_INTERVAL_NANOS - (System.nanoTime() - lastDrainStartNanos);
            if (wait <= 0) {
                if (!executor.tryExecute(ExecutionMode.ASYNC, this::drainDirtyBudgets)) {
                    abandonDrain();
                }
            } else {
                // A start that never runs (engine closed, lane refused) settles its status exceptionally.
                executor.schedule(ExecutionMode.ASYNC, Duration.ofNanos(wait), this::drainDirtyBudgets)
                        .status().whenComplete((ignored, failure) -> {
                            if (failure != null) {
                                abandonDrain();
                            }
                        });
            }
        } catch (RejectedExecutionException e) {
            abandonDrain();
        }
    }

    /**
     * A drain that cannot start drops only the budget recalculations (the next mark recreates them). Owed removes
     * and despawns stay queued: they are the only record of entities still shown on a client.
     */
    private void abandonDrain() {
        drainScheduled.set(false);
        dirtyBudgets.clear();
    }

    private void drainDirtyBudgets() {
        lastDrainStartNanos = System.nanoTime();
        try (PacketFrame frame = frameCoordinator.openFrame()) {
            try {
                drainRemoves();
                drainDespawns();
                drainDirtyEntities();
            } catch (Throwable t) {
                executor.reportUnhandled("VirtualEntityManager drain", t);
            }
            // One pass over the viewers dirty at the start: a viewer marked again meanwhile (moving entities
            // mark continuously) waits for the next drain, so the frame always closes and delivers.
            List<UUID> pass = new ArrayList<>(dirtyBudgets);
            for (UUID viewerId : pass) {
                if (!dirtyBudgets.remove(viewerId)) {
                    continue;
                }
                try {
                    recalculateRenderBudget(viewerId);
                } catch (Throwable t) {
                    executor.reportUnhandled("VirtualEntityManager budget", t);
                }
            }
        } catch (Throwable t) {
            executor.reportUnhandled("VirtualEntityManager budget", t);
        } finally {
            drainScheduled.set(false);
        }
        if (hasPendingOutput()) {
            requestDrain();
        }
    }

    /**
     * Owes {@code entityId}'s remove packet to every viewer in {@code viewerIds}; the next drain sends one packet
     * per viewer naming all ids owed to it.
     */
    @ApiStatus.Internal
    public void queueRemoves(Collection<UUID> viewerIds, int entityId) {
        for (UUID viewerId : viewerIds) {
            // Atomic per key: an add can never land in a queue the drain has already taken.
            pendingRemoves.compute(viewerId, (ignored, queue) -> {
                ConcurrentLinkedQueue<Integer> target = queue != null ? queue : new ConcurrentLinkedQueue<>();
                target.add(entityId);
                return target;
            });
        }
        requestDrain();
    }

    /** Queues {@code entity} so the next drain flushes its pending position and metadata changes. */
    @ApiStatus.Internal
    public void markEntityDirty(AbstractVirtualEntity entity) {
        dirtyEntities.add(entity);
        requestDrain();
    }

    /** Queues {@code entity} for a despawn check against {@code viewerId} in the next drain. */
    @ApiStatus.Internal
    public void queueDespawn(UUID viewerId, AbstractVirtualEntity entity) {
        pendingDespawns.compute(viewerId, (ignored, set) -> {
            Set<AbstractVirtualEntity> target = set != null ? set : ConcurrentHashMap.newKeySet();
            target.add(entity);
            return target;
        });
        requestDrain();
    }

    /**
     * Moves every owed remove, and the ids a drain took whose frame may never have run, into {@code into}, per
     * viewer, for a synchronous send. A client ignores a remove for an id it does not know, so naming one twice
     * is harmless.
     */
    private void takePendingRemoves(Map<UUID, List<Integer>> into) {
        for (UUID viewerId : List.copyOf(pendingRemoves.keySet())) {
            ConcurrentLinkedQueue<Integer> queue = pendingRemoves.remove(viewerId);
            if (queue != null) {
                into.computeIfAbsent(viewerId, ignored -> new ArrayList<>()).addAll(queue);
            }
        }
        for (UUID viewerId : List.copyOf(inFlightRemoves.keySet())) {
            List<Integer> ids = inFlightRemoves.remove(viewerId);
            if (ids != null) {
                List<Integer> target = into.computeIfAbsent(viewerId, ignored -> new ArrayList<>());
                for (Integer id : ids) {
                    if (!target.contains(id)) {
                        target.add(id);
                    }
                }
            }
        }
    }

    private boolean hasPendingOutput() {
        return !dirtyBudgets.isEmpty() || !dirtyEntities.isEmpty() || !pendingRemoves.isEmpty() || !pendingDespawns.isEmpty();
    }

    /**
     * Records one remove per viewer naming every id owed to it. Viewers the spatial index no longer knows have
     * quit and are dropped. The frame merges them with adjacent removes and shares identical id lists.
     */
    private void drainRemoves() {
        inFlightRemoves.clear();
        for (UUID viewerId : List.copyOf(pendingRemoves.keySet())) {
            List<Integer> ids = new ArrayList<>();
            // Atomic with leaving the owed map, so a shutdown always finds the ids in one of the two.
            pendingRemoves.computeIfPresent(viewerId, (ignored, queue) -> {
                ids.addAll(queue);
                inFlightRemoves.put(viewerId, ids);
                return null;
            });
            if (ids.isEmpty() || spatialIndex.point(viewerId) == null) {
                inFlightRemoves.remove(viewerId, ids);
                continue;
            }
            int[] owed = ids.stream().mapToInt(Integer::intValue).toArray();
            frameCoordinator.addOrderedRemoves(List.of(viewerId), () -> owed);
        }
    }

    private void drainDirtyEntities() {
        // One pass over the entities dirty at the start; a change made while flushing queues the entity again for the next drain.
        for (AbstractVirtualEntity entity : List.copyOf(dirtyEntities)) {
            if (!dirtyEntities.remove(entity)) {
                continue;
            }
            try {
                entity.flushPending();
            } catch (Throwable t) {
                executor.reportUnhandled("VirtualEntityManager entity flush", t);
            }
        }
    }

    private void drainDespawns() {
        for (UUID viewerId : List.copyOf(pendingDespawns.keySet())) {
            Set<AbstractVirtualEntity> entities = pendingDespawns.remove(viewerId);
            if (entities == null || spatialIndex.point(viewerId) == null) {
                continue;
            }
            frameCoordinator.addOrderedRemoves(List.of(viewerId), () -> {
                int[] ids = new int[entities.size()];
                int count = 0;
                for (AbstractVirtualEntity entity : entities) {
                    if (entity.settleDespawn(viewerId)) {
                        ids[count++] = entity.entityId();
                    }
                }
                return count == ids.length ? ids : java.util.Arrays.copyOf(ids, count);
            });
        }
    }

    @ApiStatus.Internal
    public void recalculateRenderBudget(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        Set<AbstractVirtualEntity> logical = playerLogicalViews.get(viewerId);
        if (logical == null || logical.isEmpty()) {
            lastRankedAt.remove(viewerId);
            return;
        }
        PlayerSnapshot viewerPoint = spatialIndex.point(viewerId);
        if (viewerPoint != null) {
            lastRankedAt.put(viewerId, viewerPoint);
        }
        boolean globallyBlocked = globalViewerBlacklist.contains(viewerId) || viewerPoint == null;
        boolean supportsDisplay = protocolGate.supportsDisplayEntities(viewerId);

        ViewerChunkTracker chunkTracker = spatialIndex.chunks();
        int limit = clientViewLimit;
        List<RankedEntity> candidates = new ArrayList<>(logical.size());
        for (AbstractVirtualEntity entity : logical) {
            if (globallyBlocked
                    || entity.isDestroyed()
                    || !entity.isVisible()
                    || entity.isBlacklistedFor(viewerId)
                    || (entity.requiresDisplayProtocol() && !supportsDisplay)) {
                entity.despawnFor(viewerId);
                continue;
            }
            EntityPosition pos = entity.position();
            entity.markRanked(pos);
            if (!pos.sameWorld(viewerPoint.worldId())) {
                entity.despawnFor(viewerId);
                continue;
            }
            double distSq = pos.distanceSquared(viewerPoint.x(), viewerPoint.y(), viewerPoint.z());
            boolean pinned = entity.isPinnedFor(viewerId);
            boolean desired = entity.isDesiredFor(viewerId);
            // Like vanilla tracking, an entity is only shown while the viewer's client holds its chunk.
            if (!pinned && !chunkTracker.allows(viewerId, pos.worldId(),
                    Math.floorDiv((int) Math.floor(pos.x()), 16), Math.floorDiv((int) Math.floor(pos.z()), 16))) {
                entity.despawnFor(viewerId);
                continue;
            }
            if (!pinned) {
                double range = rangeFor(entity, pos, viewerPoint);
                if (range > 0.0d) {
                    double dx = pos.x() - viewerPoint.x();
                    double dz = pos.z() - viewerPoint.z();
                    double horizontalSq = dx * dx + dz * dz;
                    if (horizontalSq > range * range) {
                        entity.despawnFor(viewerId);
                        continue;
                    }
                }
            }
            if (limit > 0 && !pinned && desired) {
                distSq *= INCUMBENT_DISTANCE_FACTOR;
            }
            candidates.add(new RankedEntity(entity, pinned, distSq));
        }

        if (candidates.isEmpty()) {
            return;
        }

        if (limit <= 0) {
            for (RankedEntity ranked : candidates) {
                ranked.entity().spawnFor(viewerId);
            }
            return;
        }
        candidates.sort(Comparator.naturalOrder());
        int unpinnedRendered = 0;
        for (RankedEntity ranked : candidates) {
            if (ranked.pinned()) {
                ranked.entity().spawnFor(viewerId);
            } else if (unpinnedRendered < limit) {
                ranked.entity().spawnFor(viewerId);
                unpinnedRendered++;
            } else {
                ranked.entity().despawnFor(viewerId);
            }
        }
    }

    @ApiStatus.Internal
    public void handlePlayerQuit(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        globalViewerBlacklist.remove(viewerId);
        dirtyBudgets.remove(viewerId);
        pendingRemoves.remove(viewerId);
        inFlightRemoves.remove(viewerId);
        pendingDespawns.remove(viewerId);
        lastRankedAt.remove(viewerId);
        Set<AbstractVirtualEntity> logical = playerLogicalViews.remove(viewerId);
        if (logical != null) {
            for (AbstractVirtualEntity entity : logical) {
                entity.clearViewerStateOnDisconnect(viewerId);
            }
        }
    }

    @ApiStatus.Internal
    public void handlePlayerWorldOrRespawn(UUID viewerId) {
        if (viewerId == null) {
            return;
        }
        Set<AbstractVirtualEntity> logical = playerLogicalViews.get(viewerId);
        if (logical == null || logical.isEmpty()) {
            return;
        }
        for (AbstractVirtualEntity entity : logical) {
            entity.clearRenderedOnWorldChange(viewerId);
        }
        markBudgetDirty(viewerId);
    }

    /**
     * Targeted cleanup sending one remove packet per affected viewer instead of broadcasting
     * across all online players.
     */
    @ApiStatus.Internal
    public void despawnAll() {
        // Before the sweep: creation reads the flag again after registering, so a late entity cannot slip past.
        stopped = true;
        Map<UUID, List<Integer>> idsByViewer = new HashMap<>();
        takePendingRemoves(idsByViewer);
        pendingDespawns.clear();
        for (AbstractVirtualEntity entity : activeEntities.values()) {
            List<UUID> rendered = entity.retire();
            if (rendered == null) {
                continue;
            }
            for (UUID viewerId : rendered) {
                idsByViewer.computeIfAbsent(viewerId, ignored -> new ArrayList<>()).add(entity.entityId());
            }
        }
        for (Map.Entry<UUID, List<Integer>> entry : idsByViewer.entrySet()) {
            PlayerSnapshot pt = spatialIndex.point(entry.getKey());
            Object handle = pt == null ? null : pt.connectionHandle();
            if (handle == null || !bridge.isHandleConnected(handle)) {
                continue;
            }
            int[] ids = entry.getValue().stream().mapToInt(Integer::intValue).toArray();
            bridge.sendPacketToHandle(handle, bridge.createRemoveEntitiesPacket(ids));
        }
        dirtyBudgets.clear();
        pendingRemoves.clear();
        inFlightRemoves.clear();
        dirtyEntities.clear();
        pendingDespawns.clear();
        activeEntities.clear();
        playerLogicalViews.clear();
        lastRankedAt.clear();
        globalViewerBlacklist.clear();
    }
}
