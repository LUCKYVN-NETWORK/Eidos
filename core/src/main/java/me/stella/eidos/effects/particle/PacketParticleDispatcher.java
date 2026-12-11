package me.stella.eidos.effects.particle;

import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.primitive.AtomicSlot;
import org.jetbrains.annotations.ApiStatus;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Packet-based particle dispatcher that rides inside open {@link PacketFrameCoordinator} frames
 * or coalesces unframed bursts over 50ms tick windows on the configured {@link ExecutionMode}. The delivery rules
 * are described on {@link ParticleDispatcher}; the public members here that are not part of that interface are
 * engine-only.
 */
public final class PacketParticleDispatcher implements ParticleDispatcher {

    public static final long FLUSH_PERIOD_MILLIS = 50L;
    public static final int MAX_PENDING_BATCHES = 4096;

    private record PendingAreaBatch(
            UUID worldId,
            double x,
            double y,
            double z,
            List<ParticleRequest> requests,
            double range,
            CompletableFuture<Integer> future
    ) {
    }

    private record PendingTargetedBatch(
            List<UUID> recipients,
            List<PositionedParticle> items,
            CompletableFuture<Integer> future
    ) {
    }

    private final PlatformBridge bridge;
    private final PlayerSpatialIndex spatialIndex;
    private final EngineExecutor executor;
    private final PacketFrameCoordinator frameCoordinator;
    private final ConnectionTrafficShaper trafficShaper;
    private final ExecutionMode executionMode;

    private final ConcurrentLinkedQueue<PendingAreaBatch> pendingAreaBatches = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<PendingTargetedBatch> pendingTargetedBatches = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingBatchCount = new AtomicInteger();
    private final AtomicSlot<TaskHandle<?>> flushTask = AtomicSlot.empty();

    private final LongAdder dispatchedPackets = new LongAdder();
    private final LongAdder droppedByCap = new LongAdder();
    private volatile boolean running = true;

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EngineExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ExecutionMode executionMode) {
        this(bridge, spatialIndex, executor, frameCoordinator,
                frameCoordinator != null
                        ? frameCoordinator.trafficShaper()
                        : new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults()),
                executionMode, true);
    }

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EngineExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ConnectionTrafficShaper trafficShaper,
                                    ExecutionMode executionMode) {
        this(bridge, spatialIndex, executor, frameCoordinator, trafficShaper, executionMode, true);
    }

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EngineExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ConnectionTrafficShaper trafficShaper,
                                    ExecutionMode executionMode,
                                    boolean startScheduler) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.frameCoordinator = frameCoordinator;
        this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper cannot be null");
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
        if (startScheduler) {
            flushTask.provide(() -> executor.scheduleAtFixedRate(
                    this.executionMode,
                    Duration.ofMillis(FLUSH_PERIOD_MILLIS),
                    Duration.ofMillis(FLUSH_PERIOD_MILLIS),
                    this::flushNow
            ));
        }
    }

    @Override
    public void dispenseBatch(UUID worldId, double x, double y, double z,
                              Collection<ParticleRequest> batch, double range) {
        deliverBatch(worldId, x, y, z, batch, range);
    }

    /**
     * Same as {@link #dispenseBatch(UUID, double, double, double, Collection, double)}, but reports delivery.
     * Intended for measurement and tests; consumers use the fire-and-forget form.
     *
     * @return a future with the number of players the batch was handed to the traffic shaper for
     * ({@code 0} when dropped or after shutdown)
     */
    @ApiStatus.Internal
    public CompletableFuture<Integer> deliverBatch(UUID worldId, double x, double y, double z,
                                                   Collection<ParticleRequest> batch, double range) {
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(batch, "batch cannot be null");
        if (!running || batch.isEmpty() || !(range > 0.0d)) {
            return CompletableFuture.completedFuture(0);
        }
        List<ParticleRequest> requests = batch.stream().filter(Objects::nonNull).toList();
        if (requests.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        if (frameCoordinator != null) {
            CompletableFuture<Integer> framed = frameCoordinator.addArea(
                    worldId, x, y, z, range,
                    () -> running ? buildAreaPackets(requests, x, y, z) : List.of()
            );
            if (framed != null) {
                return framed;
            }
        }
        if (pendingBatchCount.get() >= MAX_PENDING_BATCHES) {
            droppedByCap.increment();
            return CompletableFuture.completedFuture(0);
        }
        CompletableFuture<Integer> future = new CompletableFuture<>();
        pendingBatchCount.incrementAndGet();
        pendingAreaBatches.add(new PendingAreaBatch(worldId, x, y, z, requests, range, future));
        return future;
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, Collection<PositionedParticle> batch) {
        Objects.requireNonNull(recipients, "players cannot be null");
        Objects.requireNonNull(batch, "batch cannot be null");
        if (!running || recipients.isEmpty() || batch.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        List<UUID> targetsCopy = recipients.stream().filter(Objects::nonNull).toList();
        List<PositionedParticle> itemsCopy = batch.stream().filter(Objects::nonNull).toList();
        if (targetsCopy.isEmpty() || itemsCopy.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        if (frameCoordinator != null && frameCoordinator.isFrameOpen()) {
            return dispenseToFramed(targetsCopy, itemsCopy);
        }
        if (pendingBatchCount.get() >= MAX_PENDING_BATCHES) {
            droppedByCap.increment();
            return CompletableFuture.completedFuture(0);
        }
        CompletableFuture<Integer> future = new CompletableFuture<>();
        pendingBatchCount.incrementAndGet();
        pendingTargetedBatches.add(new PendingTargetedBatch(targetsCopy, itemsCopy, future));
        return future;
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> players, ParticleRequest request) {
        Objects.requireNonNull(players, "players cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (!running || players.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        // Players standing at the same spot share one packet sequence (one coalesce at flush time).
        Map<PositionedParticle, List<UUID>> bySpot = new LinkedHashMap<>();
        for (UUID uid : players) {
            PlayerSnapshot pt = uid == null ? null : snapshot.point(uid);
            if (pt != null) {
                bySpot.computeIfAbsent(new PositionedParticle(pt.worldId(), pt.x(), pt.y(), pt.z(), request),
                        ignored -> new ArrayList<>()).add(uid);
            }
        }
        CompletableFuture<Integer> total = CompletableFuture.completedFuture(0);
        for (Map.Entry<PositionedParticle, List<UUID>> entry : bySpot.entrySet()) {
            total = total.thenCombine(dispenseTo(entry.getValue(), List.of(entry.getKey())), Integer::sum);
        }
        return total;
    }

    /** Engine-only: sends everything queued so far; runs every {@link #FLUSH_PERIOD_MILLIS} ms on the flush task. */
    @ApiStatus.Internal
    public void flushNow() {
        if (!running || (pendingAreaBatches.isEmpty() && pendingTargetedBatches.isEmpty())) {
            return;
        }
        List<PendingAreaBatch> areaBatches = drainQueue(pendingAreaBatches);
        List<PendingTargetedBatch> targetedBatches = drainQueue(pendingTargetedBatches);
        int drainedCount = areaBatches.size() + targetedBatches.size();
        if (drainedCount == 0) {
            return;
        }
        pendingBatchCount.addAndGet(-drainedCount);

        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        if (snapshot.size() == 0) {
            completeAllZero(areaBatches, targetedBatches);
            return;
        }

        Map<UUID, List<Object>> perViewerPackets = new LinkedHashMap<>();
        List<Runnable> futureCompletions = new ArrayList<>(drainedCount);

        for (PendingAreaBatch batch : areaBatches) {
            List<UUID> viewers = snapshot.nearby(
                    batch.worldId(), batch.x(), batch.y(), batch.z(), batch.range()
            );
            if (viewers.isEmpty()) {
                futureCompletions.add(() -> batch.future().complete(0));
                continue;
            }
            List<Object> packets = buildAreaPackets(batch.requests(), batch.x(), batch.y(), batch.z());
            if (packets.isEmpty()) {
                futureCompletions.add(() -> batch.future().complete(0));
                continue;
            }
            int reached = 0;
            for (UUID pid : viewers) {
                PlayerSnapshot pt = snapshot.point(pid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    perViewerPackets.computeIfAbsent(pid, ignored -> new ArrayList<>(packets.size())).addAll(packets);
                    reached++;
                }
            }
            final int finalReached = reached;
            futureCompletions.add(() -> batch.future().complete(finalReached));
        }

        for (PendingTargetedBatch batch : targetedBatches) {
            Map<UUID, List<Object>> rawByWorld = new HashMap<>();
            for (PositionedParticle item : batch.items()) {
                if (item == null || !item.request().isValid()) {
                    continue;
                }
                ParticleRequest r = item.request();
                Object pkt = bridge.createParticlePacket(
                        r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                        item.x(), item.y(), item.z(), r.dx(), r.dy(), r.dz(), r.speed(), r.count()
                );
                if (pkt != null) {
                    rawByWorld.computeIfAbsent(item.worldId(), ignored -> new ArrayList<>()).add(pkt);
                }
            }
            if (rawByWorld.isEmpty()) {
                futureCompletions.add(() -> batch.future().complete(0));
                continue;
            }
            int reached = 0;
            for (UUID uid : batch.recipients()) {
                if (uid == null) {
                    continue;
                }
                PlayerSnapshot pt = snapshot.point(uid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    List<Object> worldPackets = rawByWorld.get(pt.worldId());
                    if (worldPackets != null && !worldPackets.isEmpty()) {
                        perViewerPackets.computeIfAbsent(uid, ignored -> new ArrayList<>(worldPackets.size()))
                                .addAll(worldPackets);
                        reached++;
                    }
                }
            }
            final int finalReached = reached;
            futureCompletions.add(() -> batch.future().complete(finalReached));
        }

        if (!perViewerPackets.isEmpty()) {
            int maxBundle = trafficShaper.config().maxBundlePackets();
            Map<List<Object>, List<Object>> coalescedCache = new HashMap<>();
            for (Map.Entry<UUID, List<Object>> entry : perViewerPackets.entrySet()) {
                UUID pid = entry.getKey();
                PlayerSnapshot pt = snapshot.point(pid);
                if (pt == null || pt.connectionHandle() == null || !bridge.isHandleConnected(pt.connectionHandle())) {
                    continue;
                }
                List<Object> raw = entry.getValue();
                int estBytes = trafficShaper.estimateListBytes(raw);
                if (!trafficShaper.allowCosmetic(pid, pt.connectionHandle(), raw.size(), estBytes)) {
                    continue;
                }
                List<Object> sends = coalescedCache.computeIfAbsent(
                        raw, list -> bridge.coalesceBounded(list, maxBundle)
                );
                trafficShaper.deliverPreCoalesced(pid, pt.connectionHandle(), sends, PacketPriority.COSMETIC);
                dispatchedPackets.add(raw.size());
            }
        }

        for (int i = 0; i < futureCompletions.size(); i++) {
            futureCompletions.get(i).run();
        }
    }

    private CompletableFuture<Integer> dispenseToFramed(List<UUID> recipients, List<PositionedParticle> items) {
        Map<UUID, List<PositionedParticle>> byWorld = new LinkedHashMap<>();
        for (PositionedParticle item : items) {
            if (item != null) {
                byWorld.computeIfAbsent(item.worldId(), ignored -> new ArrayList<>()).add(item);
            }
        }
        CompletableFuture<Integer> total = CompletableFuture.completedFuture(0);
        for (Map.Entry<UUID, List<PositionedParticle>> entry : byWorld.entrySet()) {
            List<PositionedParticle> worldItems = entry.getValue();
            CompletableFuture<Integer> reached = frameCoordinator.addTargeted(
                    recipients, entry.getKey(), () -> running ? buildTargetedPackets(worldItems) : List.of()
            );
            if (reached != null) {
                total = total.thenCombine(reached, Integer::sum);
            }
        }
        return total;
    }

    private List<Object> buildAreaPackets(List<ParticleRequest> requests, double x, double y, double z) {
        List<Object> packets = new ArrayList<>(requests.size());
        for (ParticleRequest r : requests) {
            if (r == null || !r.isValid()) {
                continue;
            }
            Object pkt = bridge.createParticlePacket(
                    r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                    x, y, z, r.dx(), r.dy(), r.dz(), r.speed(), r.count()
            );
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        return packets;
    }

    private List<Object> buildTargetedPackets(List<PositionedParticle> items) {
        List<Object> packets = new ArrayList<>(items.size());
        for (PositionedParticle item : items) {
            ParticleRequest r = item.request();
            if (!r.isValid()) {
                continue;
            }
            Object pkt = bridge.createParticlePacket(
                    r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                    item.x(), item.y(), item.z(), r.dx(), r.dy(), r.dz(), r.speed(), r.count()
            );
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        return packets;
    }

    /** Engine-only diagnostics: batches dropped because too many were pending. */
    @ApiStatus.Internal
    public long droppedByCap() {
        return droppedByCap.sum();
    }

    /** Engine-only diagnostics: particle packets handed to the traffic shaper. */
    @ApiStatus.Internal
    public long dispatchedPackets() {
        return dispatchedPackets.sum();
    }

    /** Engine-only: stops the flush task and completes pending futures with 0; later calls do nothing. */
    @ApiStatus.Internal
    public void shutdown() {
        running = false;
        flushTask.cleanupAndClear(TaskHandle::cancel);
        List<PendingAreaBatch> remainingArea = drainQueue(pendingAreaBatches);
        List<PendingTargetedBatch> remainingTargeted = drainQueue(pendingTargetedBatches);
        pendingBatchCount.set(0);
        completeAllZero(remainingArea, remainingTargeted);
    }

    private static <T> List<T> drainQueue(ConcurrentLinkedQueue<T> queue) {
        if (queue.isEmpty()) {
            return List.of();
        }
        List<T> drained = new ArrayList<>();
        T item;
        while ((item = queue.poll()) != null) {
            drained.add(item);
        }
        return drained;
    }

    private static void completeAllZero(List<PendingAreaBatch> areaBatches,
                                        List<PendingTargetedBatch> targetedBatches) {
        for (PendingAreaBatch b : areaBatches) {
            b.future().complete(0);
        }
        for (PendingTargetedBatch b : targetedBatches) {
            b.future().complete(0);
        }
    }
}
