package me.stella.eidos.platform.network;

import me.stella.eidos.platform.bridge.PlatformBridge;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;

/**
 * Graduated four-level viewer congestion control calibrated against Netty write-buffer
 * watermarks and Swift slow-consumer limits.
 */
public final class ViewerBackpressure {

    public enum CongestionLevel {
        GREEN,
        YELLOW,
        RED,
        CRITICAL
    }

    private final PlatformBridge bridge;
    private final SwiftNetworkProfile profile;
    private final long yellowMark;
    private final long redMark;
    private final long criticalMark;
    private final LongAdder redDecimated = new LongAdder();
    private final LongAdder criticalDecimated = new LongAdder();

    public ViewerBackpressure(PlatformBridge bridge, @Nullable SwiftNetworkProfile profile) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.profile = profile == null ? SwiftNetworkProfile.DEFAULT : profile;
        this.yellowMark = this.profile.yellowMarkBytes();
        this.redMark = this.profile.redMarkBytes();
        this.criticalMark = this.profile.criticalMarkBytes();
    }

    public SwiftNetworkProfile profile() {
        return profile;
    }

    public CongestionLevel levelForHandle(@Nullable Object handle) {
        if (handle == null || !bridge.isHandleConnected(handle)) {
            return CongestionLevel.GREEN;
        }
        long pending = bridge.pendingOutboundBytes(handle);
        boolean writable = bridge.isHandleWritable(handle);
        if (pending >= 0L) {
            if (pending >= criticalMark) {
                return CongestionLevel.CRITICAL;
            }
            if (pending >= redMark) {
                return CongestionLevel.RED;
            }
            if (pending >= yellowMark || !writable) {
                return CongestionLevel.YELLOW;
            }
            return CongestionLevel.GREEN;
        }
        return writable ? CongestionLevel.GREEN : CongestionLevel.YELLOW;
    }

    public boolean shouldRenderUpdate(CongestionLevel level, long sequence) {
        if (level == CongestionLevel.RED) {
            if ((sequence & 3L) == 0L) {
                return true;
            }
            redDecimated.increment();
            return false;
        }
        if (level == CongestionLevel.CRITICAL) {
            if ((sequence & 7L) == 0L) {
                return true;
            }
            criticalDecimated.increment();
            return false;
        }
        return true;
    }

    public int recommendedInterpolationTicks(CongestionLevel level, int baseTicks) {
        return switch (level) {
            case RED -> Math.max(baseTicks, 4);
            case CRITICAL -> Math.max(baseTicks, 8);
            default -> baseTicks;
        };
    }

    public long redDecimated() {
        return redDecimated.sum();
    }

    public long criticalDecimated() {
        return criticalDecimated.sum();
    }
}
