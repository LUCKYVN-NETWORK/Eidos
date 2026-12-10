package me.stella.eidos.runtime.tracking;

import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.runtime.model.EntityPosition;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Chooses, per viewer, between a compact 1/4096 fixed-point relative move and a full position sync.
 * <p>
 * A relative move only lands correctly on a client whose position equals the base the delta was computed
 * from, so the base is remembered per viewer: it is set when a viewer's spawn is built ({@link #anchor}) and
 * advanced by every move or sync handed to that viewer. A viewer without a base, a viewer whose delta exceeds
 * 8 blocks, every viewer on a world change, and every viewer once per {@link #FULL_SYNC_INTERVAL} moves get a
 * sync. Viewers sharing a base and a target share one packet instance.
 * <p>
 * Callers serialize {@link #anchor} and {@link #begin} per entity so the position a spawn carries and the
 * position of the move batches that follow it are ordered.
 */
public final class RelativeMoveTracker {

    public static final int FULL_SYNC_INTERVAL = 200;

    private record Delta(long dx, long dy, long dz) {
    }

    private final Map<UUID, long[]> bases = new HashMap<>();
    private UUID lastWorldId;
    private boolean syncNext = true;
    private int relativeMovesSinceSync;

    /** Records that {@code viewer}'s client was placed at {@code position} by a spawn. */
    public synchronized void anchor(UUID viewer, EntityPosition position) {
        Objects.requireNonNull(viewer, "viewer cannot be null");
        Objects.requireNonNull(position, "position cannot be null");
        bases.put(viewer, encode(position));
    }

    /** Drops {@code viewer}'s base; its next move is a sync. */
    public synchronized void forget(UUID viewer) {
        bases.remove(viewer);
    }

    public synchronized void clear() {
        bases.clear();
    }

    /** Makes the next batch a sync for every viewer. */
    public synchronized void reset() {
        syncNext = true;
        lastWorldId = null;
    }

    /**
     * Starts the moves of one flush towards {@code pos}. A batch that is not a move (a flush that only resyncs
     * viewers) leaves the sync counters alone.
     */
    public synchronized Batch begin(PlatformBridge bridge, int entityId, EntityPosition pos, boolean isMove) {
        Objects.requireNonNull(bridge, "bridge cannot be null");
        Objects.requireNonNull(pos, "pos cannot be null");
        boolean syncAll = isMove && (syncNext || !pos.worldId().equals(lastWorldId)
                || relativeMovesSinceSync >= FULL_SYNC_INTERVAL);
        if (syncAll) {
            syncNext = false;
            lastWorldId = pos.worldId();
            relativeMovesSinceSync = 0;
        } else if (isMove) {
            relativeMovesSinceSync++;
        }
        return new Batch(bridge, entityId, pos, encode(pos), syncAll);
    }

    /** The moves of one flush; packets are built on demand and shared between viewers that agree. */
    public final class Batch {
        private final PlatformBridge bridge;
        private final int entityId;
        private final EntityPosition pos;
        private final long[] target;
        private final boolean syncAll;
        private final byte yawByte;
        private final byte pitchByte;
        private Object syncPacket;
        private final Map<Delta, Object> deltaPackets = new HashMap<>(4);

        private Batch(PlatformBridge bridge, int entityId, EntityPosition pos, long[] target, boolean syncAll) {
            this.bridge = bridge;
            this.entityId = entityId;
            this.pos = pos;
            this.target = target;
            this.syncAll = syncAll;
            this.yawByte = (byte) target[3];
            this.pitchByte = (byte) target[4];
        }

        /**
         * The packet that brings {@code viewer}'s client to this batch's position; advances the viewer's base.
         * Returns {@code null} when the encoded move is (0, 0, 0) and the rotation bytes are unchanged for this
         * viewer, as vanilla sends nothing for movement below its encoding resolution.
         */
        public Object packetFor(UUID viewer) {
            synchronized (RelativeMoveTracker.this) {
                long[] base = bases.get(viewer);
                if (!syncAll && base != null) {
                    long dx = target[0] - base[0];
                    long dy = target[1] - base[1];
                    long dz = target[2] - base[2];
                    if (isShortRange(dx) && isShortRange(dy) && isShortRange(dz)) {
                        if (dx == 0L && dy == 0L && dz == 0L && base[3] == target[3] && base[4] == target[4]) {
                            return null; // below the encoding resolution: this client already shows the target
                        }
                        bases.put(viewer, target);
                        return deltaPackets.computeIfAbsent(new Delta(dx, dy, dz), d -> bridge.createRelativeMovePacket(
                                entityId, (short) d.dx(), (short) d.dy(), (short) d.dz(), yawByte, pitchByte,
                                d.dx() != 0L || d.dy() != 0L || d.dz() != 0L, true));
                    }
                }
                return syncFor(viewer);
            }
        }

        /** Whether {@code packet}, returned by {@link #packetFor}, is relative to the viewer's base rather than absolute. */
        public boolean isRelative(Object packet) {
            return packet != null && packet != syncPacket;
        }

        /** An absolute position packet for {@code viewer}; advances the viewer's base. */
        public Object syncFor(UUID viewer) {
            synchronized (RelativeMoveTracker.this) {
                bases.put(viewer, target);
                if (syncPacket == null) {
                    syncPacket = bridge.createPositionSyncPacket(entityId, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
                }
                return syncPacket;
            }
        }
    }

    private static long[] encode(EntityPosition pos) {
        return new long[]{encodeCoord(pos.x()), encodeCoord(pos.y()), encodeCoord(pos.z()),
                packDegrees(pos.yaw()), packDegrees(pos.pitch())};
    }

    static byte packDegrees(float degrees) {
        return (byte) Math.floor(degrees * 256.0f / 360.0f);
    }

    static long encodeCoord(double coord) {
        return Math.round(coord * 4096.0d);
    }

    private static boolean isShortRange(long delta) {
        return delta >= Short.MIN_VALUE && delta <= Short.MAX_VALUE;
    }
}
