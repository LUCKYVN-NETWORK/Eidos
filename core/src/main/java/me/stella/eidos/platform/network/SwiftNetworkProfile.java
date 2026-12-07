package me.stella.eidos.platform.network;

/**
 * Optional runtime probe for Swift server networking settings without adding a compile-time dependency.
 */
public record SwiftNetworkProfile(
        boolean swiftDetected,
        boolean zeroCopyFraming,
        int highWaterMarkBytes,
        long maxPendingOutboundBytes
) {

    public static final int DEFAULT_HIGH_WATER_MARK = 65_536;
    public static final long DEFAULT_RED_MARK = 524_288L;
    public static final long DEFAULT_CRITICAL_MARK = 2_097_152L;

    public static final SwiftNetworkProfile DEFAULT =
            new SwiftNetworkProfile(false, false, DEFAULT_HIGH_WATER_MARK, 0L);

    private static final String SWIFT_CONFIG_CLASS = "org.dreeam.leaf.config.modules.network.SwiftNetworkConfig";
    private static final String SWIFT_UTIL_CLASS = "me.stella.swift.network.SwiftNetworkUtil";

    public static SwiftNetworkProfile detect() {
        try {
            Class<?> configClass = Class.forName(SWIFT_CONFIG_CLASS);
            Class.forName(SWIFT_UTIL_CLASS);
            boolean zeroCopy = configClass.getField("zeroCopyOutboundFraming").getBoolean(null);
            int highWaterMark = configClass.getField("writeBufferHighWaterMark").getInt(null);
            long maxPending = configClass.getField("maxPendingOutboundBytes").getLong(null);
            return new SwiftNetworkProfile(true, zeroCopy, highWaterMark, maxPending);
        } catch (Throwable ignored) {
            return DEFAULT;
        }
    }

    public long yellowMarkBytes() {
        return highWaterMarkBytes > 0 ? highWaterMarkBytes : DEFAULT_HIGH_WATER_MARK;
    }

    public long redMarkBytes() {
        long yellow = yellowMarkBytes();
        long red = Math.max(DEFAULT_RED_MARK, yellow * 2L);
        if (maxPendingOutboundBytes > 0L) {
            red = Math.min(red, Math.max(yellow, maxPendingOutboundBytes / 8L));
        }
        return red;
    }

    public long criticalMarkBytes() {
        long red = redMarkBytes();
        long critical = Math.max(DEFAULT_CRITICAL_MARK, red * 2L);
        if (maxPendingOutboundBytes > 0L) {
            long cap = Math.max(red, maxPendingOutboundBytes / 4L);
            critical = Math.min(critical, cap);
        }
        return Math.max(critical, red);
    }

    public String describe() {
        if (!swiftDetected) {
            return "Standard Paper/Leaf Netty mode (yellow=" + yellowMarkBytes()
                    + "B, red=" + redMarkBytes() + "B, critical=" + criticalMarkBytes() + "B)";
        }
        return "Swift hybrid mode active (zeroCopy=" + zeroCopyFraming
                + ", highWaterMark=" + yellowMarkBytes()
                + "B, maxPending=" + maxPendingOutboundBytes
                + "B, red=" + redMarkBytes()
                + "B, critical=" + criticalMarkBytes() + "B)";
    }
}
