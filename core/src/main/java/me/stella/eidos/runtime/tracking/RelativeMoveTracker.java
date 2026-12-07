package me.stella.eidos.runtime.tracking;

import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.runtime.model.EntityPosition;

import java.util.Objects;
import java.util.UUID;

/**
 * Computes compact 1/4096 fixed-point relative move packets when deltas are within 8 blocks,
 * falling back to full position syncs every 200 moves or on large teleports / world changes.
 */
public final class RelativeMoveTracker {

    public static final int FULL_SYNC_INTERVAL = 200;

    private boolean initialized;
    private UUID lastWorldId;
    private long encodedX;
    private long encodedY;
    private long encodedZ;
    private int relativeMovesSinceSync;

    public synchronized Object buildMovePacket(PlatformBridge bridge, int entityId, EntityPosition pos) {
        Objects.requireNonNull(bridge, "bridge cannot be null");
        Objects.requireNonNull(pos, "pos cannot be null");

        long targetX = encodeCoord(pos.x());
        long targetY = encodeCoord(pos.y());
        long targetZ = encodeCoord(pos.z());

        boolean worldChanged = !initialized || !pos.worldId().equals(lastWorldId);
        long dx = targetX - encodedX;
        long dy = targetY - encodedY;
        long dz = targetZ - encodedZ;

        boolean withinShortRange = !worldChanged
                && relativeMovesSinceSync < FULL_SYNC_INTERVAL
                && isShortRange(dx) && isShortRange(dy) && isShortRange(dz);

        if (!withinShortRange) {
            initialized = true;
            lastWorldId = pos.worldId();
            encodedX = targetX;
            encodedY = targetY;
            encodedZ = targetZ;
            relativeMovesSinceSync = 0;
            return bridge.createPositionSyncPacket(entityId, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
        }

        encodedX = targetX;
        encodedY = targetY;
        encodedZ = targetZ;
        relativeMovesSinceSync++;

        byte yawByte = (byte) Math.floor(pos.yaw() * 256.0f / 360.0f);
        byte pitchByte = (byte) Math.floor(pos.pitch() * 256.0f / 360.0f);
        boolean hasPos = dx != 0L || dy != 0L || dz != 0L;
        return bridge.createRelativeMovePacket(entityId, (short) dx, (short) dy, (short) dz,
                yawByte, pitchByte, hasPos, true);
    }

    public synchronized void reset() {
        initialized = false;
        lastWorldId = null;
        relativeMovesSinceSync = 0;
    }

    static long encodeCoord(double coord) {
        return Math.round(coord * 4096.0d);
    }

    private static boolean isShortRange(long delta) {
        return delta >= Short.MIN_VALUE && delta <= Short.MAX_VALUE;
    }
}
