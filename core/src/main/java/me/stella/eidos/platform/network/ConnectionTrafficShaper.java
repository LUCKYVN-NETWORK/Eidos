package me.stella.eidos.platform.network;

import me.stella.eidos.platform.bridge.PlatformBridge;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

/**
 * Per-viewer packet traffic shaper enforcing Netty channel writability backpressure,
 * cosmetic burst budgets, bounded bundle chunking, and virtual-thread inter-chunk pacing.
 */
public final class ConnectionTrafficShaper {

    private static final long TICK_WINDOW_MILLIS = 50L;

    private static final class ViewerBudget {
        private double byteTokens;
        private long lastRefillMillis;
        private long windowStartMillis;
        private int cosmeticPacketsInWindow;

        private ViewerBudget(double initialTokens, long now) {
            this.byteTokens = initialTokens;
            this.lastRefillMillis = now;
            this.windowStartMillis = now;
        }

        private synchronized boolean tryConsumeCosmetic(int packetCount,
                                                        int estimatedBytes,
                                                        TrafficShaperConfig config,
                                                        long now) {
            refillBytes(config, now);
            if ((now - windowStartMillis) >= TICK_WINDOW_MILLIS) {
                windowStartMillis = now;
                cosmeticPacketsInWindow = 0;
            }
            if (cosmeticPacketsInWindow + packetCount > config.maxCosmeticPacketsPerViewerPerTick()) {
                return false;
            }
            if (byteTokens < estimatedBytes) {
                return false;
            }
            cosmeticPacketsInWindow += packetCount;
            byteTokens -= estimatedBytes;
            return true;
        }

        private synchronized boolean consumeBytesAndCheckPace(int bytes,
                                                              TrafficShaperConfig config,
                                                              long now) {
            refillBytes(config, now);
            byteTokens = Math.max(-config.maxBytesPerViewerPerTick() * 2.0d, byteTokens - bytes);
            return byteTokens < 0.0d;
        }

        private void refillBytes(TrafficShaperConfig config, long now) {
            long elapsed = Math.max(0L, now - lastRefillMillis);
            if (elapsed > 0L) {
                double maxBurst = config.maxBytesPerViewerPerTick() * 2.0d;
                double refillPerMilli = config.maxBytesPerViewerPerTick() / (double) TICK_WINDOW_MILLIS;
                byteTokens = Math.min(maxBurst, byteTokens + (elapsed * refillPerMilli));
                lastRefillMillis = now;
            }
        }
    }

    private final PlatformBridge bridge;
    private final TrafficShaperConfig config;
    private final SwiftNetworkProfile swiftProfile;
    private final ViewerBackpressure backpressure;
    private final LongSupplier clockMillis;
    private final Pacer pacer;
    private final ConcurrentHashMap<UUID, ViewerBudget> budgets = new ConcurrentHashMap<>();

    private final LongAdder shedBackpressurePackets = new LongAdder();
    private final LongAdder shedCosmeticPackets = new LongAdder();
    private final LongAdder pacedChunks = new LongAdder();
    private final LongAdder deliveredBytes = new LongAdder();
    private final LongAdder deliveredChunks = new LongAdder();

    public ConnectionTrafficShaper(PlatformBridge bridge, TrafficShaperConfig config) {
        this(bridge, config, SwiftNetworkProfile.DEFAULT, System::currentTimeMillis);
    }

    public ConnectionTrafficShaper(PlatformBridge bridge, TrafficShaperConfig config, LongSupplier clockMillis) {
        this(bridge, config, SwiftNetworkProfile.DEFAULT, clockMillis);
    }

    public ConnectionTrafficShaper(PlatformBridge bridge, TrafficShaperConfig config, SwiftNetworkProfile swiftProfile) {
        this(bridge, config, swiftProfile, System::currentTimeMillis);
    }

    /** Blocks the delivering thread between paced chunks. Replaceable so tests can run pacing on a logical clock. */
    @FunctionalInterface
    public interface Pacer {
        void pause(long millis) throws InterruptedException;
    }

    public ConnectionTrafficShaper(PlatformBridge bridge,
                                   TrafficShaperConfig config,
                                   SwiftNetworkProfile swiftProfile,
                                   LongSupplier clockMillis) {
        this(bridge, config, swiftProfile, clockMillis, Thread::sleep);
    }

    public ConnectionTrafficShaper(PlatformBridge bridge,
                                   TrafficShaperConfig config,
                                   SwiftNetworkProfile swiftProfile,
                                   LongSupplier clockMillis,
                                   Pacer pacer) {
        this.pacer = Objects.requireNonNull(pacer, "pacer cannot be null");
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.swiftProfile = swiftProfile == null ? SwiftNetworkProfile.DEFAULT : swiftProfile;
        this.backpressure = new ViewerBackpressure(this.bridge, this.swiftProfile);
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
    }

    public TrafficShaperConfig config() {
        return config;
    }

    public SwiftNetworkProfile swiftProfile() {
        return swiftProfile;
    }

    public ViewerBackpressure backpressure() {
        return backpressure;
    }

    public boolean allowCosmetic(UUID viewerId, @Nullable Object handle, int packetCount, int estimatedBytes) {
        if (viewerId == null || handle == null || !bridge.isHandleConnected(handle)) {
            return false;
        }
        if (!bridge.isHandleWritable(handle)
                || backpressure.levelForHandle(handle) != ViewerBackpressure.CongestionLevel.GREEN) {
            shedBackpressurePackets.add(Math.max(1, packetCount));
            return false;
        }
        ViewerBudget budget = budgetFor(viewerId);
        if (!budget.tryConsumeCosmetic(packetCount, estimatedBytes, config, clockMillis.getAsLong())) {
            shedCosmeticPackets.add(Math.max(1, packetCount));
            return false;
        }
        return true;
    }

    public void deliver(UUID viewerId, @Nullable Object handle, List<Object> rawPackets, PacketPriority priority) {
        if (viewerId == null || handle == null || rawPackets == null || rawPackets.isEmpty()) {
            return;
        }
        if (!bridge.isHandleConnected(handle)) {
            return;
        }
        if (priority == PacketPriority.COSMETIC) {
            int estBytes = estimateListBytes(rawPackets);
            if (!allowCosmetic(viewerId, handle, rawPackets.size(), estBytes)) {
                return;
            }
            List<Object> chunks = bridge.coalesceBounded(rawPackets, config.maxBundlePackets());
            deliverPreCoalescedInternal(viewerId, handle, chunks, PacketPriority.COSMETIC, false);
            return;
        }
        List<Object> chunks = bridge.coalesceBounded(rawPackets, config.maxBundlePackets());
        deliverPreCoalescedInternal(viewerId, handle, chunks, priority, true);
    }

    /**
     * Delivers already-coalesced bundle chunks to {@code handle}, pacing multi-chunk bursts
     * when chunk count or byte budget exceeds per-tick thresholds.
     */
    public void deliverPreCoalesced(UUID viewerId,
                                    @Nullable Object handle,
                                    List<Object> chunks,
                                    PacketPriority priority) {
        deliverPreCoalescedInternal(viewerId, handle, chunks, priority, true);
    }

    /**
     * Engine-only: single-pass admission and single-pass byte accounting for already-coalesced chunks.
     *
     * @return {@code true} if chunks were handed to the connection handle
     */
    @ApiStatus.Internal
    public boolean tryDeliverPreCoalesced(UUID viewerId,
                                          @Nullable Object handle,
                                          List<Object> chunks,
                                          int rawPacketCount,
                                          int estimatedBytes,
                                          PacketPriority priority) {
        if (viewerId == null || handle == null || chunks == null || chunks.isEmpty()) {
            return false;
        }
        if (!bridge.isHandleConnected(handle)) {
            return false;
        }
        PacketPriority effectivePriority = priority == null ? PacketPriority.NORMAL : priority;
        int packetCount = Math.max(1, rawPacketCount);
        int estBytes = Math.max(0, estimatedBytes);
        boolean accountBytes = true;

        if (effectivePriority == PacketPriority.COSMETIC) {
            if (!bridge.isHandleWritable(handle)
                    || backpressure.levelForHandle(handle) != ViewerBackpressure.CongestionLevel.GREEN) {
                shedBackpressurePackets.add(packetCount);
                return false;
            }
            if (!budgetFor(viewerId).tryConsumeCosmetic(packetCount, estBytes, config, clockMillis.getAsLong())) {
                shedCosmeticPackets.add(packetCount);
                return false;
            }
            accountBytes = false;
        } else if (effectivePriority != PacketPriority.CRITICAL) {
            if (!bridge.isHandleWritable(handle)) {
                shedBackpressurePackets.add(packetCount);
                return false;
            }
        }

        return deliverPreCoalescedInternal(viewerId, handle, chunks, effectivePriority, accountBytes);
    }

    private boolean deliverPreCoalescedInternal(UUID viewerId,
                                                @Nullable Object handle,
                                                List<Object> chunks,
                                                PacketPriority priority,
                                                boolean accountBytes) {
        if (viewerId == null || handle == null || chunks == null || chunks.isEmpty()) {
            return false;
        }
        ViewerBudget budget = budgetFor(viewerId);
        if (chunks.size() == 1) {
            if (!bridge.isHandleConnected(handle)) {
                return false;
            }
            Object chunk = chunks.get(0);
            int chunkBytes = bridge.estimatePacketBytes(chunk);
            if (accountBytes) {
                budget.consumeBytesAndCheckPace(chunkBytes, config, clockMillis.getAsLong());
            }
            bridge.sendPacketToHandle(handle, chunk);
            deliveredChunks.increment();
            deliveredBytes.add(chunkBytes);
            return true;
        }

        int maxChunksNoPace = config.maxChunksPerViewerPerTick();
        boolean anySent = false;

        for (int i = 0; i < chunks.size(); i++) {
            if (!bridge.isHandleConnected(handle)) {
                return anySent;
            }
            Object chunk = chunks.get(i);
            int chunkBytes = bridge.estimatePacketBytes(chunk);
            boolean overByteBudget = accountBytes
                    && budget.consumeBytesAndCheckPace(chunkBytes, config, clockMillis.getAsLong());
            ViewerBackpressure.CongestionLevel level = i > 0
                    ? backpressure.levelForHandle(handle)
                    : ViewerBackpressure.CongestionLevel.GREEN;
            boolean congested = level == ViewerBackpressure.CongestionLevel.RED
                    || level == ViewerBackpressure.CongestionLevel.CRITICAL
                    || !bridge.isHandleWritable(handle);
            boolean shouldPace = i >= maxChunksNoPace || (i > 0 && overByteBudget)
                    || (i > 0 && priority != PacketPriority.CRITICAL && congested);

            if (shouldPace && config.pacingDelayMillis() > 0L) {
                pacedChunks.increment();
                long delayMs = level == ViewerBackpressure.CongestionLevel.CRITICAL
                        ? config.pacingDelayMillis() * 2L
                        : config.pacingDelayMillis();
                try {
                    pacer.pause(delayMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return anySent;
                }
                if (!bridge.isHandleConnected(handle)) {
                    return anySent;
                }
            }

            bridge.sendPacketToHandle(handle, chunk);
            deliveredChunks.increment();
            deliveredBytes.add(chunkBytes);
            anySent = true;
        }
        return anySent;
    }

    public int estimateListBytes(List<Object> packets) {
        if (packets == null || packets.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < packets.size(); i++) {
            total += bridge.estimatePacketBytes(packets.get(i));
        }
        return total;
    }

    public void forgetViewer(UUID viewerId) {
        if (viewerId != null) {
            budgets.remove(viewerId);
        }
    }

    public void clear() {
        budgets.clear();
    }

    public long shedBackpressurePackets() {
        return shedBackpressurePackets.sum();
    }

    public long shedCosmeticPackets() {
        return shedCosmeticPackets.sum();
    }

    public long pacedChunks() {
        return pacedChunks.sum();
    }

    public long deliveredBytes() {
        return deliveredBytes.sum();
    }

    public long deliveredChunks() {
        return deliveredChunks.sum();
    }

    public int activeTrackedViewers() {
        return budgets.size();
    }

    private ViewerBudget budgetFor(UUID viewerId) {
        long now = clockMillis.getAsLong();
        return budgets.computeIfAbsent(viewerId,
                ignored -> new ViewerBudget(config.maxBytesPerViewerPerTick() * 2.0d, now));
    }
}
