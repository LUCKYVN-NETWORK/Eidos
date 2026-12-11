package me.stella.eidos.effects.sound;

import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import org.bukkit.SoundCategory;
import org.jetbrains.annotations.ApiStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Packet-based sound dispatcher with 0.5-block coordinate quantization, 50ms tick aggregation,
 * priority safety cap, soft distance culling, 50ms per-sound cooldowns, and per-player token buckets.
 * The delivery rules are described on {@link SoundDispatcher}; plugins use that interface through
 * {@code EidosService#sounds()}, and the public members here that are not part of it are engine-only.
 */
public final class PacketSoundDispatcher implements SoundDispatcher {

    public static final long FLUSH_PERIOD_MILLIS = 50L;
    public static final int DEFAULT_MAX_SOUNDS_PER_TICK = 500;
    public static final long SOUND_COOLDOWN_MILLIS = 50L;
    public static final double SOFT_CULL_RATIO = 0.64d;
    public static final long CAP_WARNING_COOLDOWN_MILLIS = 5_000L;

    public record SoundKey(
            UUID worldId,
            Object soundIdentity,
            SoundCategory category,
            int qx, int qy, int qz,
            int qVol, int qPitch
    ) {
    }

    public record PendingSound(
            UUID worldId,
            SoundRequest request,
            double x, double y, double z,
            double range
    ) {
    }

    public static final class SoundBudget {
        private static final double MAX_TOKENS = 20.0d;
        private static final double REFILL_PER_SECOND = 20.0d;

        private final LongSupplier clockMillis;
        private double tokens = MAX_TOKENS;
        private long lastRefillMillis;

        public SoundBudget(LongSupplier clockMillis) {
            this.clockMillis = clockMillis;
            this.lastRefillMillis = clockMillis.getAsLong();
        }

        public synchronized boolean consume(int cost, SoundPriority priority) {
            if (priority == SoundPriority.CRITICAL) {
                return true;
            }
            long now = clockMillis.getAsLong();
            double deltaSec = Math.max(0L, now - lastRefillMillis) / 1000.0d;
            tokens = Math.min(MAX_TOKENS, tokens + (deltaSec * REFILL_PER_SECOND));
            lastRefillMillis = now;
            if (tokens >= cost) {
                tokens -= cost;
                return true;
            }
            return false;
        }
    }

    private final PlatformBridge bridge;
    private final PlayerSpatialIndex spatialIndex;
    private final EngineExecutor executor;
    private final ConnectionTrafficShaper trafficShaper;
    private final Logger logger;
    private final ExecutionMode executionMode;
    private final int maxSoundsPerTick;
    private final LongSupplier clockMillis;

    private final ConcurrentHashMap<SoundKey, PendingSound> pendingSounds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, SoundBudget> budgets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Map<Object, Long>> lastPlayed = new ConcurrentHashMap<>();
    private final AtomicSlot<TaskHandle<?>> flushTask = AtomicSlot.empty();

    private final LongAdder dispatchedPackets = new LongAdder();
    private final LongAdder droppedByCap = new LongAdder();
    private final LongAdder droppedByCooldown = new LongAdder();
    private final LongAdder droppedByBudget = new LongAdder();
    private final LongAdder suppressedCapWarnings = new LongAdder();
    private final AtomicLong lastCapWarningMillis = new AtomicLong(Long.MIN_VALUE);
    private volatile boolean running = true;

    public PacketSoundDispatcher(PlatformBridge bridge,
                                 PlayerSpatialIndex spatialIndex,
                                 EngineExecutor executor,
                                 Logger logger,
                                 ExecutionMode executionMode,
                                 int maxSoundsPerTick) {
        this(bridge, spatialIndex, executor,
                new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults()),
                logger, executionMode, maxSoundsPerTick, System::currentTimeMillis, true);
    }

    public PacketSoundDispatcher(PlatformBridge bridge,
                                 PlayerSpatialIndex spatialIndex,
                                 EngineExecutor executor,
                                 ConnectionTrafficShaper trafficShaper,
                                 Logger logger,
                                 ExecutionMode executionMode,
                                 int maxSoundsPerTick) {
        this(bridge, spatialIndex, executor, trafficShaper, logger, executionMode, maxSoundsPerTick,
                System::currentTimeMillis, true);
    }

    public PacketSoundDispatcher(PlatformBridge bridge,
                                 PlayerSpatialIndex spatialIndex,
                                 EngineExecutor executor,
                                 Logger logger,
                                 ExecutionMode executionMode,
                                 int maxSoundsPerTick,
                                 LongSupplier clockMillis,
                                 boolean startScheduler) {
        this(bridge, spatialIndex, executor,
                new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults(), clockMillis),
                logger, executionMode, maxSoundsPerTick, clockMillis, startScheduler);
    }

    public PacketSoundDispatcher(PlatformBridge bridge,
                                 PlayerSpatialIndex spatialIndex,
                                 EngineExecutor executor,
                                 ConnectionTrafficShaper trafficShaper,
                                 Logger logger,
                                 ExecutionMode executionMode,
                                 int maxSoundsPerTick,
                                 LongSupplier clockMillis,
                                 boolean startScheduler) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
        this.maxSoundsPerTick = Math.max(1, maxSoundsPerTick);
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
        if (startScheduler) {
            flushTask.provide(() -> executor.scheduleAtFixedRate(
                    executionMode,
                    Duration.ofMillis(FLUSH_PERIOD_MILLIS),
                    Duration.ofMillis(FLUSH_PERIOD_MILLIS),
                    this::flushNow
            ));
        }
    }

    @Override
    public void dispense(UUID worldId, double x, double y, double z, SoundRequest request, double range) {
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (!running || !(range > 0.0d)) {
            return;
        }
        SoundKey key = new SoundKey(
                worldId,
                request.identityKey(),
                request.category(),
                quantiseCoord(x),
                quantiseCoord(y),
                quantiseCoord(z),
                quantiseParam(request.volume()),
                quantiseParam(request.pitch())
        );
        PendingSound incoming = new PendingSound(worldId, request, x, y, z, range);
        pendingSounds.merge(key, incoming, PacketSoundDispatcher::mergePending);
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, UUID worldId,
                                                 double x, double y, double z, SoundRequest request) {
        Objects.requireNonNull(recipients, "players cannot be null");
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (!running || recipients.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        List<UUID> targetsCopy = copyNonNull(recipients);
        if (targetsCopy.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return supplyOrZero(() -> {
            if (!running) {
                return 0;
            }
            PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
            if (snapshot.size() == 0) {
                return 0;
            }
            Object packet = buildPacket(request, x, y, z);
            if (packet == null) {
                return 0;
            }
            int sent = 0;
            for (UUID uid : targetsCopy) {
                PlayerSnapshot pt = snapshot.point(uid);
                if (pt != null && worldId.equals(pt.worldId()) && deliverDirect(uid, pt, packet, request.priority())) {
                    sent++;
                }
            }
            return sent;
        });
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SoundRequest request) {
        Objects.requireNonNull(players, "players cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (!running || players.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        List<UUID> targetsCopy = copyNonNull(players);
        if (targetsCopy.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return supplyOrZero(() -> {
            if (!running) {
                return 0;
            }
            PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
            int sent = 0;
            for (UUID uid : targetsCopy) {
                PlayerSnapshot pt = snapshot.point(uid);
                if (pt == null) {
                    continue;
                }
                Object packet = buildPacket(request, pt.x(), pt.y(), pt.z());
                if (packet != null && deliverDirect(uid, pt, packet, request.priority())) {
                    sent++;
                }
            }
            return sent;
        });
    }

    private static List<UUID> copyNonNull(Collection<UUID> source) {
        List<UUID> out = new ArrayList<>(source.size());
        for (UUID id : source) {
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    private CompletableFuture<Integer> supplyOrZero(java.util.concurrent.Callable<Integer> task) {
        try {
            return executor.supply(executionMode, task).exceptionally(ex -> {
                if (!running || isRejected(ex)) {
                    return 0;
                }
                throw ex instanceof CompletionException ce ? ce : new CompletionException(ex);
            });
        } catch (RejectedExecutionException rejected) {
            return CompletableFuture.completedFuture(0);
        }
    }

    private static boolean isRejected(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof RejectedExecutionException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /** Hands one prebuilt packet to one viewer's traffic shaper, shedding it on a congested connection. */
    private boolean deliverDirect(UUID viewerId, PlayerSnapshot viewer, Object packet, SoundPriority priority) {
        Object handle = viewer.connectionHandle();
        if (handle == null || !bridge.isHandleConnected(handle)) {
            return false;
        }
        ViewerBackpressure.CongestionLevel level = trafficShaper.backpressure().levelForHandle(handle);
        if ((priority == SoundPriority.AMBIENT
                && (level != ViewerBackpressure.CongestionLevel.GREEN || !bridge.isHandleWritable(handle)))
                || (priority == SoundPriority.IMPORTANT
                && (level == ViewerBackpressure.CongestionLevel.RED || level == ViewerBackpressure.CongestionLevel.CRITICAL))) {
            droppedByBudget.increment();
            return false;
        }
        PacketPriority pktPriority = switch (priority) {
            case CRITICAL -> PacketPriority.CRITICAL;
            case IMPORTANT -> PacketPriority.NORMAL;
            case AMBIENT -> PacketPriority.COSMETIC;
        };
        trafficShaper.deliverPreCoalesced(viewerId, handle, List.of(packet), pktPriority);
        dispatchedPackets.increment();
        return true;
    }

    /** Engine-only: sends everything queued so far; runs every {@link #FLUSH_PERIOD_MILLIS} ms on the flush task. */
    @ApiStatus.Internal
    public void flushNow() {
        if (!running || pendingSounds.isEmpty()) {
            return;
        }
        List<PendingSound> batch = drain(pendingSounds);
        if (batch.isEmpty()) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (batch.size() > maxSoundsPerTick) {
            int dropped = batch.size() - maxSoundsPerTick;
            droppedByCap.add(dropped);
            long prevWarn = lastCapWarningMillis.get();
            if (prevWarn == Long.MIN_VALUE || (now - prevWarn) >= CAP_WARNING_COOLDOWN_MILLIS) {
                if (lastCapWarningMillis.compareAndSet(prevWarn, now)) {
                    long suppressed = suppressedCapWarnings.sumThenReset();
                    String extra = suppressed > 0 ? " (" + suppressed + " earlier warnings suppressed)" : "";
                    logger.warning("[Eidos] Sound cap exceeded (" + batch.size() + " > " + maxSoundsPerTick
                            + "). Dropping " + dropped + " lowest-priority sounds." + extra);
                } else {
                    suppressedCapWarnings.increment();
                }
            } else {
                suppressedCapWarnings.increment();
            }
            batch.sort(Comparator.comparingInt(s -> s.request().priority().ordinal()));
            batch = new ArrayList<>(batch.subList(0, maxSoundsPerTick));
        }

        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        Map<UUID, PlayerSnapshot> players = snapshot.byPlayer();
        budgets.keySet().retainAll(players.keySet());
        lastPlayed.keySet().retainAll(players.keySet());
        if (players.isEmpty()) {
            return;
        }

        Map<UUID, List<Object>> perViewerPackets = new LinkedHashMap<>();
        Map<UUID, PacketPriority> perViewerPriority = new HashMap<>();

        for (PendingSound pending : batch) {
            List<UUID> viewerIds = snapshot.nearby(
                    pending.worldId(), pending.x(), pending.y(), pending.z(), pending.range()
            );
            if (viewerIds.isEmpty()) {
                continue;
            }
            Object packet = buildPacket(pending.request(), pending.x(), pending.y(), pending.z());
            if (packet == null) {
                continue;
            }
            double rangeSq = pending.range() * pending.range();
            Object soundId = pending.request().identityKey();
            for (UUID pid : viewerIds) {
                PlayerSnapshot pt = players.get(pid);
                if (pt == null || pt.connectionHandle() == null || !bridge.isHandleConnected(pt.connectionHandle())) {
                    continue;
                }
                double dx = pt.x() - pending.x();
                double dy = pt.y() - pending.y();
                double dz = pt.z() - pending.z();
                double distSq = dx * dx + dy * dy + dz * dz;
                SoundPriority effectivePriority = computeEffectivePriority(
                        pending.request().priority(), distSq, rangeSq
                );

                // Shed non-critical sounds on congested connections
                ViewerBackpressure.CongestionLevel level = trafficShaper.backpressure()
                        .levelForHandle(pt.connectionHandle());
                if (effectivePriority == SoundPriority.AMBIENT
                        && (level != ViewerBackpressure.CongestionLevel.GREEN || !bridge.isHandleWritable(pt.connectionHandle()))) {
                    droppedByBudget.increment();
                    continue;
                }
                if (effectivePriority == SoundPriority.IMPORTANT
                        && (level == ViewerBackpressure.CongestionLevel.RED
                        || level == ViewerBackpressure.CongestionLevel.CRITICAL)) {
                    droppedByBudget.increment();
                    continue;
                }

                Map<Object, Long> playerLast = lastPlayed.computeIfAbsent(pid, ignored -> new ConcurrentHashMap<>());
                if (!checkCooldown(playerLast, soundId, now, effectivePriority)) {
                    droppedByCooldown.increment();
                    continue;
                }
                SoundBudget budget = budgets.computeIfAbsent(pid, ignored -> new SoundBudget(clockMillis));
                if (budget.consume(1, effectivePriority)) {
                    playerLast.put(soundId, now);
                    perViewerPackets.computeIfAbsent(pid, ignored -> new ArrayList<>(4)).add(packet);
                    if (effectivePriority == SoundPriority.CRITICAL) {
                        perViewerPriority.put(pid, PacketPriority.CRITICAL);
                    } else {
                        perViewerPriority.putIfAbsent(pid, PacketPriority.NORMAL);
                    }
                    dispatchedPackets.increment();
                } else {
                    droppedByBudget.increment();
                }
            }
        }

        if (perViewerPackets.isEmpty()) {
            return;
        }
        int maxBundle = trafficShaper.config().maxBundlePackets();
        Map<List<Object>, List<Object>> coalescedCache = new HashMap<>();
        for (Map.Entry<UUID, List<Object>> entry : perViewerPackets.entrySet()) {
            UUID pid = entry.getKey();
            PlayerSnapshot pt = players.get(pid);
            if (pt == null || pt.connectionHandle() == null || !bridge.isHandleConnected(pt.connectionHandle())) {
                continue;
            }
            List<Object> sends = coalescedCache.computeIfAbsent(
                    entry.getValue(), list -> bridge.coalesceBounded(list, maxBundle)
            );
            PacketPriority priority = perViewerPriority.getOrDefault(pid, PacketPriority.NORMAL);
            trafficShaper.deliverPreCoalesced(pid, pt.connectionHandle(), sends, priority);
        }
    }

    /** Engine-only: releases the per-player cooldown and token bucket state; called when the player leaves. */
    @ApiStatus.Internal
    public void forgetPlayer(UUID playerId) {
        if (playerId != null) {
            budgets.remove(playerId);
            lastPlayed.remove(playerId);
        }
    }

    /** Engine-only: stops the flush task and discards queued sounds; later calls do nothing. */
    @ApiStatus.Internal
    public void shutdown() {
        running = false;
        flushTask.cleanupAndClear(TaskHandle::cancel);
        pendingSounds.clear();
        budgets.clear();
        lastPlayed.clear();
    }

    /** Engine-only diagnostics: number of merged sounds waiting for the next flush. */
    @ApiStatus.Internal
    public int pendingCount() {
        return pendingSounds.size();
    }

    /** Engine-only diagnostics: sound packets handed to the traffic shaper. */
    @ApiStatus.Internal
    public long dispatchedPackets() {
        return dispatchedPackets.sum();
    }

    /** Engine-only diagnostics: sounds dropped by the per-flush cap. */
    @ApiStatus.Internal
    public long droppedByCap() {
        return droppedByCap.sum();
    }

    /** Engine-only diagnostics: sounds dropped by the per-player cooldown. */
    @ApiStatus.Internal
    public long droppedByCooldown() {
        return droppedByCooldown.sum();
    }

    /** Engine-only diagnostics: sounds dropped by congestion or the per-player budget. */
    @ApiStatus.Internal
    public long droppedByBudget() {
        return droppedByBudget.sum();
    }

    private Object buildPacket(SoundRequest request, double x, double y, double z) {
        long seed = ThreadLocalRandom.current().nextLong();
        if (request.sound() != null) {
            return bridge.createSoundPacket(
                    request.sound(), request.category(), x, y, z, request.volume(), request.pitch(), seed
            );
        }
        return bridge.createSoundPacketByKey(
                request.soundKey(), request.category(), x, y, z, request.volume(), request.pitch(), seed
        );
    }


    static int quantiseCoord(double coord) {
        return (int) Math.floor(coord * 2.0d);
    }

    static int quantiseParam(float param) {
        return (int) Math.floor(param * 10.0f);
    }

    static PendingSound mergePending(PendingSound existing, PendingSound incoming) {
        if (existing == null) {
            return incoming;
        }
        if (incoming == null) {
            return existing;
        }
        boolean existingHigher = existing.request().priority().ordinal() <= incoming.request().priority().ordinal();
        SoundPriority winningPriority = existingHigher ? existing.request().priority() : incoming.request().priority();
        double winningRange = Math.max(existing.range(), incoming.range());
        PendingSound base = existingHigher ? existing : incoming;
        SoundRequest req = new SoundRequest(
                base.request().sound(),
                base.request().soundKey(),
                base.request().category(),
                base.request().volume(),
                base.request().pitch(),
                winningPriority
        );
        return new PendingSound(base.worldId(), req, base.x(), base.y(), base.z(), winningRange);
    }

    static SoundPriority computeEffectivePriority(SoundPriority original, double distSq, double rangeSq) {
        if (original == SoundPriority.IMPORTANT && distSq > rangeSq * SOFT_CULL_RATIO) {
            return SoundPriority.AMBIENT;
        }
        return original;
    }

    static boolean checkCooldown(Map<Object, Long> playerLast, Object soundId, long nowMillis, SoundPriority priority) {
        if (priority == SoundPriority.CRITICAL) {
            return true;
        }
        Long last = playerLast.get(soundId);
        return last == null || (nowMillis - last) >= SOUND_COOLDOWN_MILLIS;
    }

    private static <K, V> List<V> drain(ConcurrentHashMap<K, V> map) {
        if (map.isEmpty()) {
            return List.of();
        }
        List<V> drained = new ArrayList<>();
        for (K key : map.keySet()) {
            V value = map.remove(key);
            if (value != null) {
                drained.add(value);
            }
        }
        return drained;
    }
}
