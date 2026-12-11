package me.stella.eidos.platform.network;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.primitive.SerialPipeline;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Tick-scoped packet coalescing coordinator. Collects packets across multiple subsystems inside
 * a {@link PacketFrame}, coalesces each viewer's sequence into bounded {@code ClientboundBundlePacket}s
 * on a virtual thread, sheds cosmetic bursts on backpressured connections, and preserves strict
 * per-viewer FIFO ordering via {@link SerialPipeline}.
 */
public final class PacketFrameCoordinator {

    private static final long BUILD_WAIT_SECONDS = 5L;
    /**
     * Lane of every viewer pipeline. A reserved viewer's pipeline waits for its frame to build (see
     * {@link #awaitBuilt}); that wait parks a virtual thread cheaply, but on a pooled lane it would hold a
     * pool thread per waiting viewer and could starve the pool that builds the frame.
     */
    private static final ExecutionMode PIPELINE_LANE = ExecutionMode.VIRTUAL;

    private record Op(
            List<UUID> viewers,
            UUID worldId,
            double x,
            double y,
            double z,
            double radius,
            boolean ordered,
            PacketPriority priority,
            Supplier<List<Object>> build,
            Supplier<int[]> removeIds,
            CompletableFuture<Integer> reached,
            OrderedGate gate
    ) {
    }

    /** The part of a viewer's core packet list that one gated op contributed. */
    private record Slice(int start, int end, OrderedGate gate) {
    }

    /**
     * One viewer's packets in assembly order. {@code removeRun} holds the entity ids of the adjacent remove ops
     * seen since the viewer's last non-remove packets; it becomes a single remove packet in {@code core} when
     * the viewer next receives other core packets, and at the end of assembly.
     */
    private static final class ViewerBuffers {
        final List<Object> core = new ArrayList<>();
        final List<Object> cosmetic = new ArrayList<>();
        final TreeSet<Integer> removeRun = new TreeSet<>();
        /** Allocated by the first gated op; most viewers have none. */
        List<Slice> slices;

        List<Object> core() {
            return core;
        }

        List<Object> cosmetic() {
            return cosmetic;
        }
    }

    private record Delivery(
            List<Object> coreRaw,
            PacketPriority corePriority,
            List<Object> cosmeticRaw,
            int cosmeticEstimatedBytes,
            List<Object> combinedSends,
            Map<List<Object>, List<Object>> sharedCoalesceCache,
            List<Slice> slices
    ) {
        List<Object> coreSends(PlatformBridge bridge, int maxPerBundle) {
            if (coreRaw.isEmpty()) {
                return List.of();
            }
            synchronized (sharedCoalesceCache) {
                return sharedCoalesceCache.computeIfAbsent(
                        coreRaw, list -> bridge.coalesceBounded(list, maxPerBundle)
                );
            }
        }
    }

    private final PlatformBridge bridge;
    private final EngineExecutor executor;
    private final PlayerSpatialIndex spatialIndex;
    private final ConnectionTrafficShaper trafficShaper;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, SerialPipeline> pipelines = new ConcurrentHashMap<>();
    private final SerialPipeline discardingPipeline;
    private final ThreadLocal<List<Op>> openFrame = new ThreadLocal<>();

    private final LongAdder frames = new LongAdder();
    private final LongAdder deliveredPackets = new LongAdder();
    private final LongAdder deliveredSends = new LongAdder();

    public PacketFrameCoordinator(PlatformBridge bridge,
                                  EngineExecutor executor,
                                  PlayerSpatialIndex spatialIndex,
                                  Logger logger) {
        this(bridge, executor, spatialIndex,
                new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults()), logger);
    }

    public PacketFrameCoordinator(PlatformBridge bridge,
                                  EngineExecutor executor,
                                  PlayerSpatialIndex spatialIndex,
                                  ConnectionTrafficShaper trafficShaper,
                                  Logger logger) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.discardingPipeline = SerialPipeline.discarding(executor, PIPELINE_LANE, logger);
    }

    public ConnectionTrafficShaper trafficShaper() {
        return trafficShaper;
    }

    public PacketFrame openFrame() {
        if (openFrame.get() != null) {
            return PacketFrame.NOOP;
        }
        List<Op> ops = new ArrayList<>();
        openFrame.set(ops);
        AtomicBoolean closed = new AtomicBoolean(false);
        return () -> {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            if (openFrame.get() == ops) {
                openFrame.remove();
            }
            if (!ops.isEmpty()) {
                submit(ops);
            }
        };
    }

    public boolean isFrameOpen() {
        return openFrame.get() != null;
    }

    /**
     * The viewer's ordered delivery pipeline. A viewer the spatial index does not know (not yet joined, or
     * already departed) has no connection to deliver to, so it gets a shared pipeline that drops every task
     * and no mapping is created; this keeps in-flight work from recreating a pipeline after
     * {@link #forgetViewer}.
     */
    public SerialPipeline pipelineFor(UUID viewerId) {
        Objects.requireNonNull(viewerId, "viewerId cannot be null");
        SerialPipeline pipeline = pipelines.computeIfAbsent(viewerId, ignored ->
                spatialIndex.point(viewerId) == null ? null : new SerialPipeline(executor, PIPELINE_LANE, logger));
        return pipeline != null ? pipeline : discardingPipeline;
    }

    public void forgetViewer(UUID viewerId) {
        if (viewerId != null) {
            SerialPipeline removed = pipelines.remove(viewerId);
            if (removed != null) {
                removed.clear();
            }
            trafficShaper.forgetViewer(viewerId);
        }
    }

    public void clearAllPipelines() {
        for (SerialPipeline pipeline : pipelines.values()) {
            pipeline.clear();
        }
        pipelines.clear();
    }

    public boolean addOrdered(Collection<UUID> viewers, Supplier<List<Object>> build) {
        return addOrdered(viewers, PacketPriority.NORMAL, build);
    }

    public boolean addOrdered(Collection<UUID> viewers, PacketPriority priority, Supplier<List<Object>> build) {
        return addOrdered(viewers, priority, build, null);
    }

    /**
     * Records an ordered op whose packets pass through {@code gate} on each target viewer's pipeline just before
     * they are sent; see {@link OrderedGate}.
     */
    public boolean addOrdered(Collection<UUID> viewers, PacketPriority priority, Supplier<List<Object>> build,
                              OrderedGate gate) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return false;
        }
        PacketPriority safePriority = priority == null ? PacketPriority.NORMAL : priority;
        ops.add(new Op(copyNonNull(viewers), null, 0, 0, 0, 0, true, safePriority, build, null, null, gate));
        return true;
    }

    /**
     * Records entity removals in the open frame. Adjacent remove ops for the same viewer merge into one
     * {@code ClientboundRemoveEntitiesPacket} naming each id once; any other core packet to that viewer ends the
     * run, so order against spawns and updates is preserved. Viewers whose runs hold the same ids share one
     * packet instance within the frame, so the coalesce step runs once for them. The supplier runs at assembly
     * and may return {@code null} or an empty array when the removal no longer applies.
     *
     * @return {@code false} when no frame is open
     */
    public boolean addOrderedRemoves(Collection<UUID> viewers, Supplier<int[]> ids) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return false;
        }
        Objects.requireNonNull(ids, "ids cannot be null");
        ops.add(new Op(copyNonNull(viewers), null, 0, 0, 0, 0, true, PacketPriority.CRITICAL, null, ids, null, null));
        return true;
    }

    public CompletableFuture<Integer> addTargeted(Collection<UUID> viewers, UUID worldId, Supplier<List<Object>> build) {
        return addTargeted(viewers, worldId, PacketPriority.COSMETIC, build);
    }

    public CompletableFuture<Integer> addTargeted(Collection<UUID> viewers, UUID worldId,
                                                  PacketPriority priority, Supplier<List<Object>> build) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return null;
        }
        CompletableFuture<Integer> reached = new CompletableFuture<>();
        PacketPriority safePriority = priority == null ? PacketPriority.COSMETIC : priority;
        ops.add(new Op(copyNonNull(viewers), worldId, 0, 0, 0, 0, false, safePriority, build, null, reached, null));
        return reached;
    }

    public CompletableFuture<Integer> addArea(UUID worldId, double x, double y, double z, double radius,
                                              Supplier<List<Object>> build) {
        return addArea(worldId, x, y, z, radius, PacketPriority.COSMETIC, build);
    }

    public CompletableFuture<Integer> addArea(UUID worldId, double x, double y, double z, double radius,
                                              PacketPriority priority, Supplier<List<Object>> build) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return null;
        }
        CompletableFuture<Integer> reached = new CompletableFuture<>();
        PacketPriority safePriority = priority == null ? PacketPriority.COSMETIC : priority;
        ops.add(new Op(null, worldId, x, y, z, radius, false, safePriority, build, null, reached, null));
        return reached;
    }

    public long frames() {
        return frames.sum();
    }

    public long deliveredPackets() {
        return deliveredPackets.sum();
    }

    public long deliveredSends() {
        return deliveredSends.sum();
    }

    private void submit(List<Op> ops) {
        frames.increment();
        CompletableFuture<Map<UUID, Delivery>> built = new CompletableFuture<>();
        Set<UUID> reserved = new LinkedHashSet<>();
        for (Op op : ops) {
            if (op.ordered()) {
                reserved.addAll(op.viewers());
            }
        }
        for (UUID viewer : reserved) {
            pipelineFor(viewer).schedule(() -> deliver(viewer, awaitBuilt(built, viewer)));
        }
        FrameJob job = new FrameJob(ops, built, reserved);
        try {
            if (!executor.tryExecute(ExecutionMode.VIRTUAL, job)) {
                fail(ops, built, new RejectedExecutionException("Virtual lane rejected the packet frame"));
            }
        } catch (RuntimeException failure) {
            fail(ops, built, failure);
        }
    }

    /**
     * One frame's assembly and delivery: a single object handed straight to the virtual lane, settled
     * through {@link #fail} if the lane drops it.
     */
    private final class FrameJob implements AbandonableTask {

        private final List<Op> ops;
        private final CompletableFuture<Map<UUID, Delivery>> built;
        private final Set<UUID> reserved;
        private final ClassLoader loader;

        private FrameJob(List<Op> ops, CompletableFuture<Map<UUID, Delivery>> built, Set<UUID> reserved) {
            this.ops = ops;
            this.built = built;
            this.reserved = reserved;
            this.loader = Thread.currentThread().getContextClassLoader();
        }

        @Override
        public void run() {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            thread.setContextClassLoader(loader);
            try {
                Map<UUID, Delivery> perViewer = assemble(ops);
                built.complete(perViewer);
                perViewer.forEach((viewer, delivery) -> {
                    if (reserved.contains(viewer)) {
                        return;
                    }
                    try {
                        deliver(viewer, delivery);
                    } catch (RuntimeException failure) {
                        logger.log(Level.WARNING, "Packet frame delivery failed for " + viewer, failure);
                    }
                });
            } catch (Throwable failure) {
                fail(ops, built, failure);
            } finally {
                thread.setContextClassLoader(previous);
            }
        }

        @Override
        public void abandoned(Throwable reason) {
            fail(ops, built, reason);
        }
    }

    private void fail(List<Op> ops, CompletableFuture<Map<UUID, Delivery>> built, Throwable failure) {
        if (built.completeExceptionally(failure)) {
            logger.log(Level.WARNING, "Packet frame failed to build; packets dropped", failure);
        }
        for (Op op : ops) {
            if (op.reached() != null) {
                op.reached().complete(0);
            }
        }
    }

    private Delivery awaitBuilt(CompletableFuture<Map<UUID, Delivery>> built, UUID viewer) {
        assert built.isDone() || Thread.currentThread().isVirtual()
                : "packet frame pipeline blocked a platform thread; pipelines must run on " + PIPELINE_LANE;
        try {
            Map<UUID, Delivery> result = built.get(BUILD_WAIT_SECONDS, TimeUnit.SECONDS);
            return result == null ? null : result.get(viewer);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            return null;
        }
    }

    private Map<UUID, Delivery> assemble(List<Op> ops) {
        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        Map<UUID, ViewerBuffers> buffersByViewer = new LinkedHashMap<>();
        Map<UUID, PacketPriority> corePriorityByViewer = new HashMap<>();

        Map<List<Integer>, Object> removePackets = new HashMap<>();

        for (Op op : ops) {
            int reached = 0;
            try {
                if (op.removeIds() != null) {
                    int[] ids = op.removeIds().get();
                    if (ids != null && ids.length > 0) {
                        for (UUID viewer : resolveTargets(op, snapshot)) {
                            ViewerBuffers buffers = buffersByViewer.computeIfAbsent(viewer, ignored -> new ViewerBuffers());
                            for (int id : ids) {
                                buffers.removeRun.add(id);
                            }
                            corePriorityByViewer.merge(viewer, op.priority(),
                                    (x, y) -> x.ordinal() <= y.ordinal() ? x : y);
                            reached++;
                        }
                    }
                } else {
                    List<Object> packets = op.build().get();
                    if (packets != null && !packets.isEmpty()) {
                        for (UUID viewer : resolveTargets(op, snapshot)) {
                            ViewerBuffers buffers = buffersByViewer.computeIfAbsent(viewer, ignored -> new ViewerBuffers());
                            if (op.priority() == PacketPriority.COSMETIC) {
                                buffers.cosmetic().addAll(packets);
                            } else {
                                flushRemoveRun(buffers, removePackets);
                                int sliceStart = buffers.core().size();
                                buffers.core().addAll(packets);
                                if (op.gate() != null) {
                                    if (buffers.slices == null) {
                                        buffers.slices = new ArrayList<>(2);
                                    }
                                    buffers.slices.add(new Slice(sliceStart, sliceStart + packets.size(), op.gate()));
                                }
                                corePriorityByViewer.merge(viewer, op.priority(),
                                        (x, y) -> x.ordinal() <= y.ordinal() ? x : y);
                            }
                            reached++;
                        }
                    }
                }
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Packet frame entry failed to build; skipped", failure);
            }
            if (op.reached() != null) {
                op.reached().complete(reached);
            }
        }
        for (ViewerBuffers buffers : buffersByViewer.values()) {
            try {
                flushRemoveRun(buffers, removePackets);
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Packet frame remove failed to build; skipped", failure);
                buffers.removeRun.clear();
            }
        }
        if (buffersByViewer.isEmpty()) {
            return Map.of();
        }

        int maxPerBundle = trafficShaper.config().maxBundlePackets();
        Map<List<Object>, List<Object>> coalescedCache = new HashMap<>();
        Map<UUID, Delivery> perViewer = new LinkedHashMap<>(buffersByViewer.size() * 2);

        for (Map.Entry<UUID, ViewerBuffers> entry : buffersByViewer.entrySet()) {
            UUID viewer = entry.getKey();
            ViewerBuffers buffers = entry.getValue();
            List<Object> core = buffers.core();
            List<Object> cosmetic = buffers.cosmetic();

            List<Object> combinedRaw;
            if (core.isEmpty()) {
                combinedRaw = cosmetic;
            } else if (cosmetic.isEmpty()) {
                combinedRaw = core;
            } else {
                combinedRaw = new ArrayList<>(core.size() + cosmetic.size());
                combinedRaw.addAll(core);
                combinedRaw.addAll(cosmetic);
            }
            List<Object> combinedSends = combinedRaw.isEmpty()
                    ? List.of()
                    : coalescedCache.computeIfAbsent(
                            combinedRaw, list -> bridge.coalesceBounded(list, maxPerBundle)
                    );

            int cosmeticBytes = cosmetic.isEmpty() ? 0 : trafficShaper.estimateListBytes(cosmetic);
            PacketPriority corePriority = corePriorityByViewer.getOrDefault(viewer, PacketPriority.NORMAL);
            perViewer.put(viewer, new Delivery(
                    core, corePriority, cosmetic, cosmeticBytes, combinedSends, coalescedCache, buffers.slices
            ));
        }
        return perViewer;
    }

    /** Emits the viewer's pending remove ids as one packet, shared across viewers with the same ids. */
    private void flushRemoveRun(ViewerBuffers buffers, Map<List<Integer>, Object> removePackets) {
        if (buffers.removeRun.isEmpty()) {
            return;
        }
        List<Integer> key = List.copyOf(buffers.removeRun);
        buffers.removeRun.clear();
        buffers.core().add(removePackets.computeIfAbsent(key,
                ids -> bridge.createRemoveEntitiesPacket(ids.stream().mapToInt(Integer::intValue).toArray())));
    }

    private static List<UUID> resolveTargets(Op op, PlayerSpatialIndex.WorldSpatialSnapshot snapshot) {
        if (op.viewers() == null) {
            return op.worldId() == null ? List.of()
                    : snapshot.nearby(op.worldId(), op.x(), op.y(), op.z(), op.radius());
        }
        if (op.worldId() == null) {
            return op.viewers();
        }
        List<UUID> inWorld = new ArrayList<>(op.viewers().size());
        for (UUID viewer : op.viewers()) {
            PlayerSnapshot pt = snapshot.point(viewer);
            if (pt != null && op.worldId().equals(pt.worldId())) {
                inWorld.add(viewer);
            }
        }
        return inWorld;
    }

    private void deliver(UUID viewer, Delivery delivery) {
        if (delivery == null) {
            return;
        }
        PlayerSnapshot pt = spatialIndex.point(viewer);
        Object handle = pt == null ? null : pt.connectionHandle();
        if (handle == null || !bridge.isHandleConnected(handle)) {
            return;
        }
        if (delivery.slices() != null) {
            delivery = applyGates(viewer, delivery);
        }

        if (delivery.cosmeticRaw().isEmpty()) {
            if (!delivery.combinedSends().isEmpty()) {
                trafficShaper.deliverPreCoalesced(viewer, handle, delivery.combinedSends(), delivery.corePriority());
                deliveredPackets.add(bridge.packetCount(delivery.coreRaw()));
                deliveredSends.add(delivery.combinedSends().size());
            }
            return;
        }

        int cosmeticCount = bridge.packetCount(delivery.cosmeticRaw());
        boolean allowCosmetic = trafficShaper.allowCosmetic(
                viewer, handle, cosmeticCount, delivery.cosmeticEstimatedBytes()
        );
        if (allowCosmetic) {
            PacketPriority eff = delivery.coreRaw().isEmpty() ? PacketPriority.COSMETIC : delivery.corePriority();
            trafficShaper.deliverPreCoalesced(viewer, handle, delivery.combinedSends(), eff);
            deliveredPackets.add(bridge.packetCount(delivery.coreRaw()) + cosmeticCount);
            deliveredSends.add(delivery.combinedSends().size());
        } else if (!delivery.coreRaw().isEmpty()) {
            // Cosmetic burst was shed due to backpressure/budget, but CRITICAL/NORMAL core packets still go through!
            List<Object> coreSends = delivery.coreSends(bridge, trafficShaper.config().maxBundlePackets());
            trafficShaper.deliverPreCoalesced(viewer, handle, coreSends, delivery.corePriority());
            deliveredPackets.add(bridge.packetCount(delivery.coreRaw()));
            deliveredSends.add(coreSends.size());
        }
    }

    /**
     * Runs each gated op's gate in record order. When every gate lets its packets through unchanged the shared
     * delivery is returned as is; otherwise the viewer's core list is rebuilt and coalesced for it alone.
     */
    private Delivery applyGates(UUID viewer, Delivery delivery) {
        List<Object> raw = delivery.coreRaw();
        List<Object> rebuilt = null;
        int copied = 0;
        for (Slice slice : delivery.slices()) {
            List<Object> verdict;
            try {
                verdict = slice.gate().admit(viewer, raw.subList(slice.start(), slice.end()));
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Delivery gate failed for " + viewer + "; packets sent unchanged", failure);
                continue;
            }
            if (verdict == null) {
                continue;
            }
            if (rebuilt == null) {
                rebuilt = new ArrayList<>(raw.size());
            }
            rebuilt.addAll(raw.subList(copied, slice.start()));
            rebuilt.addAll(verdict);
            copied = slice.end();
        }
        if (rebuilt == null) {
            return delivery;
        }
        rebuilt.addAll(raw.subList(copied, raw.size()));
        List<Object> cosmetic = delivery.cosmeticRaw();
        List<Object> combined = rebuilt;
        if (!cosmetic.isEmpty()) {
            combined = new ArrayList<>(rebuilt.size() + cosmetic.size());
            combined.addAll(rebuilt);
            combined.addAll(cosmetic);
        }
        int maxPerBundle = trafficShaper.config().maxBundlePackets();
        List<Object> sends = combined.isEmpty() ? List.of() : bridge.coalesceBounded(combined, maxPerBundle);
        return new Delivery(rebuilt, delivery.corePriority(), cosmetic, delivery.cosmeticEstimatedBytes(),
                sends, new HashMap<>(), null);
    }

    private static List<UUID> copyNonNull(Collection<UUID> viewers) {
        List<UUID> copy = new ArrayList<>(viewers.size());
        for (UUID viewer : viewers) {
            if (viewer != null) {
                copy.add(viewer);
            }
        }
        return copy;
    }
}
