package me.stella.eidos.platform;

import me.stella.eidos.execution.EidosExecutor;
import me.stella.eidos.execution.ExecutionMode;
import me.stella.eidos.execution.SerialPipeline;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Tick-scoped packet coalescing coordinator. Collects packets across multiple subsystems inside
 * a {@link PacketFrame}, coalesces each viewer's sequence into minimal {@code ClientboundBundlePacket}s
 * on a virtual thread, and preserves strict per-viewer FIFO ordering via {@link SerialPipeline}.
 */
public final class PacketFrameCoordinator {

    private static final long BUILD_WAIT_SECONDS = 5L;

    private record Op(
            List<UUID> viewers,
            UUID worldId,
            double x,
            double y,
            double z,
            double radius,
            boolean ordered,
            Supplier<List<Object>> build,
            CompletableFuture<Integer> reached
    ) {
    }

    private record Delivery(List<Object> sends, int rawPacketCount) {
    }

    private final PlatformBridge bridge;
    private final EidosExecutor executor;
    private final PlayerSpatialIndex spatialIndex;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, SerialPipeline> pipelines = new ConcurrentHashMap<>();
    private final ThreadLocal<List<Op>> openFrame = new ThreadLocal<>();

    private final LongAdder frames = new LongAdder();
    private final LongAdder deliveredPackets = new LongAdder();
    private final LongAdder deliveredSends = new LongAdder();

    public PacketFrameCoordinator(PlatformBridge bridge,
                                  EidosExecutor executor,
                                  PlayerSpatialIndex spatialIndex,
                                  Logger logger) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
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

    public SerialPipeline pipelineFor(UUID viewerId) {
        Objects.requireNonNull(viewerId, "viewerId cannot be null");
        return pipelines.computeIfAbsent(viewerId, ignored ->
                new SerialPipeline(executor, ExecutionMode.VIRTUAL, logger));
    }

    public void forgetViewer(UUID viewerId) {
        if (viewerId != null) {
            SerialPipeline removed = pipelines.remove(viewerId);
            if (removed != null) {
                removed.clear();
            }
        }
    }

    public void clearAllPipelines() {
        for (SerialPipeline pipeline : pipelines.values()) {
            pipeline.clear();
        }
        pipelines.clear();
    }

    public boolean addOrdered(Collection<UUID> viewers, Supplier<List<Object>> build) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return false;
        }
        ops.add(new Op(copyNonNull(viewers), null, 0, 0, 0, 0, true, build, null));
        return true;
    }

    public CompletableFuture<Integer> addTargeted(Collection<UUID> viewers, UUID worldId, Supplier<List<Object>> build) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return null;
        }
        CompletableFuture<Integer> reached = new CompletableFuture<>();
        ops.add(new Op(copyNonNull(viewers), worldId, 0, 0, 0, 0, false, build, reached));
        return reached;
    }

    public CompletableFuture<Integer> addArea(UUID worldId, double x, double y, double z, double radius,
                                              Supplier<List<Object>> build) {
        List<Op> ops = openFrame.get();
        if (ops == null) {
            return null;
        }
        CompletableFuture<Integer> reached = new CompletableFuture<>();
        ops.add(new Op(null, worldId, x, y, z, radius, false, build, reached));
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
        try {
            executor.submit(ExecutionMode.VIRTUAL, () -> {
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
            }).status().whenComplete((ignored, failure) -> {
                if (failure != null) {
                    fail(ops, built, failure);
                }
            });
        } catch (RuntimeException failure) {
            fail(ops, built, failure);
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
        Map<UUID, List<Object>> rawPerViewer = new LinkedHashMap<>();
        for (Op op : ops) {
            int reached = 0;
            try {
                List<Object> packets = op.build().get();
                if (packets != null && !packets.isEmpty()) {
                    for (UUID viewer : resolveTargets(op, snapshot)) {
                        rawPerViewer.computeIfAbsent(viewer, ignored -> new ArrayList<>()).addAll(packets);
                        reached++;
                    }
                }
            } catch (RuntimeException failure) {
                logger.log(Level.WARNING, "Packet frame entry failed to build; skipped", failure);
            }
            if (op.reached() != null) {
                op.reached().complete(reached);
            }
        }
        if (rawPerViewer.isEmpty()) {
            return Map.of();
        }
        Map<List<Object>, List<Object>> coalescedCache = new HashMap<>();
        Map<UUID, Delivery> perViewer = new LinkedHashMap<>(rawPerViewer.size() * 2);
        for (Map.Entry<UUID, List<Object>> entry : rawPerViewer.entrySet()) {
            List<Object> raw = entry.getValue();
            List<Object> sends = coalescedCache.computeIfAbsent(raw, bridge::coalesce);
            perViewer.put(entry.getKey(), new Delivery(sends, raw.size()));
        }
        return perViewer;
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
        if (delivery == null || delivery.sends().isEmpty()) {
            return;
        }
        PlayerSnapshot pt = spatialIndex.point(viewer);
        Object handle = pt == null ? null : pt.connectionHandle();
        if (handle == null || !bridge.isHandleConnected(handle)) {
            return;
        }
        bridge.sendPacketsToHandle(handle, delivery.sends());
        deliveredPackets.add(delivery.rawPacketCount());
        deliveredSends.add(delivery.sends().size());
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
